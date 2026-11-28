# 03 · 支付状态机与转移表

> Phase 0 工件 · 单调状态机 · 所有重试语义在此锁定

---

## 1. 状态图

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT : create order (201)
    PENDING_PAYMENT --> PAID : APPROVE [guard: stock >= qty] / atomic tx
    PENDING_PAYMENT --> PENDING_PAYMENT : DECLINE / no side effect
    PAID --> PAID : APPROVE or DECLINE retry [any key] / no-op replay
    PAID --> [*]
```

**核心性质**：`PAID` 是吸收态（终态），**没有任何出边指向 `PENDING_PAYMENT`**。任何试图回退的路径都必须被拒绝或安全忽略。

---

## 2. 状态定义

| 状态 | 含义 | `paid_at` | 库存 | 小票 |
|---|---|---|---|---|
| `PENDING_PAYMENT` | 订单已建、价格已快照、等待支付 | `NULL` | **未扣** | 不可用（409 `ORDER_NOT_PAID`） |
| `PAID` | 支付已确认、库存已扣 | 非 `NULL` | **已扣恰好一次** | 可用 |

---

## 3. 显式转移表

| # | From | Event | Guard（事务内复核） | Effects（同一事务） | 对外结果 | version |
|---|---|---|---|---|---|---|
| T1 | — | create order | 校验通过、库存 advisory 够 | 插 orders(PENDING) + order_lines + idem record | 201 Order | 0 |
| T2 | PENDING | `APPROVE` | `status==PENDING` AND 所有 item `stock>=qty` | 条件扣库（每行受影响数=1）+ `status=PAID` + `paid_at=now` + `version++` + idem record | 200 `{outcome: APPROVED, order}` | **+1 恰好一次** |
| T3 | PENDING | `DECLINE` | `status==PENDING` | 无业务写入；可记录 attempt（可选） | 200 `{outcome: DECLINED, order}` | 不变 |
| T4 | PAID | `APPROVE`（**任意 key**） | `status==PAID` | **no-op**；重放首次 APPROVED 结果 | 200 `{outcome: APPROVED, order(PAID)}` | 不变 |
| T5 | PAID | `DECLINE`（**任意 key**） | `status==PAID` | **no-op**；重放 APPROVED 结果，**不得回退** | 200 `{outcome: APPROVED, order(PAID)}` | 不变 |
| T6 | PENDING | `APPROVE` 库存不足 | `stock<qty` | **整笔回滚**，无扣库/无状态变更 | 409 `INSUFFICIENT_STOCK` | 不变 |
| T7 | 任意 | 同 key 异 payload/outcome | `payload_hash` 不匹配 | 不覆盖原记录 | 409 `IDEMPOTENCY_KEY_REUSED` | 不变 |

> `[D]` T5 的对外 `outcome` 取 `APPROVED` 而不是 `DECLINED`：因为实体已经是 PAID，返回 DECLINED 会让客户端误以为支付失败。这是"支付重试必须无害"的语义落点，须写入契约与测试。

---

## 4. 禁止转移清单（负向事实，必须保留）

| 禁止项 | 原因 | 期望表现 |
|---|---|---|
| `PAID → PENDING_PAYMENT` | 单调状态机；迟到的 DECLINE 不得撤销已确认支付 | no-op（T5） |
| `PAID` 再次扣库 | 恰好一次扣减 | no-op（T4） |
| `PENDING` 库存不足却转 PAID | 规范规则 5 | 409 + 回滚（T6） |
| DECLINE 扣库 | 规范规则 4"non-destructive" | 库存不变（T3） |
| 同 key 异 payload 覆盖原响应 | 规范规则 6 + fixtures | 409 + 原记录不变（T7） |
| 建单期扣库 | DECLINE 必须非破坏性 | 建单只插单不碰库存 |

---

## 5. 幂等与"回执未知"规则

### 5.1 两层防护
1. **第一层 · key 重放**：`(PAY, key)` 命中且 hash 相同 → 直接返回 `response_snapshot`，不进入业务。
2. **第二层 · 状态守卫**：即使 key 不同，只要 `status==PAID` → T4/T5 no-op。

> 规范只要求创建期"同 key 同 payload"幂等；支付期额外要求"不同 key 重试也无害"。因此**状态守卫是必需的，不能只靠 key**——这是本切片最容易被答辩追问的点。

### 5.2 `UNKNOWN_CLIENT_RECEIPT`（提交后传输中断）
| 阶段 | 处理 |
|---|---|
| 事务已提交，响应未送达 | 状态为事实来源：客户端用**同 key/同请求**重试 → 拿到原 `response_snapshot`；用新 key → 由状态守卫 T4/T5 返回 PAID 结果 |
| 事务未提交即失败 | 客户端重试按正常 T2/T6 处理；不得存在半条库存或半条事件 |
| 禁止行为 | **不得**自动换新 key 重做支付；**不得**在客户端超时后无条件再次扣库 |

### 5.3 事件与成功命令（若启用 `event_outbox` `[S]`）
- `PaymentApproved` 事件、成功命令结果、库存扣减、`status=PAID` 在**同一事务**提交。
- 幂等重放（T4/T5）与 DECLINE（T3）**不产生**新的业务事件。
- 事件表 `event_id` 唯一；后续迁移异步 provider 时作为 outbox 消费，见 ADR-006。

---

## 6. 状态机不变量（供 `04-invariants.md` 引用）

- S-1：`status=PAID ⟺ paid_at != NULL`。
- S-2：`version` 在 T2 恰好 +1；T1 为 0；T3/T4/T5/T6/T7 不变。
- S-3：订单生命周期内库存扣减次数 ∈ {0, 1}，且为 1 当且仅当经过 T2。
- S-4：任何 PAID 订单都能取到小票；任何 PENDING 订单都取不到。
- S-5：状态转移只能在事务提交时对外可见；失败不留半条。

---

## 7. 测试锚点（期望结果见 `07-expected-results.md`）

| 用例 | 覆盖转移 | 关键断言 |
|---|---|---|
| O05 declined | T3 | status 仍 PENDING；stock 不变；receipt 409 |
| O06 success+retry | T2 → T4/T5 | 一次 PAID、一次扣库、version=1、重放不增 |
| O07 last-item race | T2 vs T6 | 至多一个成功；无负库存；失者 409 |
| O09 unpaid receipt | — | 409 ORDER_NOT_PAID |
| O10 key conflict on pay | T7 | 原结果不变 |
