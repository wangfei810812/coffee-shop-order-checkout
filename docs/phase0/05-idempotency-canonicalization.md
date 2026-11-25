# 05 · 幂等键生命周期与 payload canonicalization

> Phase 0 工件 · 定义"相同"的精确含义 · 双 scope 隔离

---

## 1. 为什么要 canonicalization

规范只说"同 key 同 payload 不重复建单、同 key 异 payload 冲突"，但**未定义 payload 相同是字节相同还是语义相同** `[U]`。

本工程决策 `[D]`：**语义级相同**。否则以下情况会被误判为冲突，破坏 API 兼容性：
- JSON 对象键顺序不同（`{"customerName":"Alex","items":...}` vs 反序）；
- 数字写法不同（`1` vs `1.0`， schema 为 integer，须归一为整数）；
- 无关空白差异；
- `items[]` 内行顺序不同（购物车是集合语义）；
- Unicode 组合字符差异（`é` 的 NFC/NFD）。

> 注意：canonicalization **只用于幂等比较键**，不改变持久化顺序、不改变响应体。响应永远使用首次成功时的原始表示。

---

## 2. Canonical form 算法（确定性，语言无关）

对 `CreateOrderRequest` / `MockPaymentRequest` 分别定义。步骤：

1. **类型归一**：按 OpenAPI schema 强制类型。`quantity`、`priceMinor` 等 integer 字段统一为十进制整数（拒绝 `1.0`/`"1"` 或归一后校验——本工程取**拒绝非整数字面量**，避免隐式接受）。
2. **Unicode 归一**：所有字符串做 NFC 规范化。
3. **对象键排序**：递归按键的 Unicode 码点升序遍历。
4. **数组排序**：`items[]` 按 `(itemId, quantity)` 元组升序排序；重复 `itemId` 不合并（见 `DUPLICATE_ORDER_LINE` `[U]`）。
5. **丢弃未知字段**：schema 未声明的字段不参与哈希（但要记录"存在未知字段"警告；本工程选择**忽略**未知字段而非拒绝，保证前向兼容 `[D]`）。
6. **空值处理**：`null` 与缺失字段**不同**；缺失必填字段在校验阶段已被 400 拒绝，不进入哈希。
7. **序列化**：无空白、UTF-8、键排序后的紧凑 JSON。
8. **哈希**：`SHA-256(canonical_json_bytes)` → 小写十六进制字符串。

**示例（应判为相同 payload）**
```
A: {"items":[{"quantity":2,"itemId":"cappuccino"},{"itemId":"croissant","quantity":1}],"customerName":"Alex"}
B: {"customerName":"Alex","items":[{"itemId":"croissant","quantity":1},{"itemId":"cappuccino","quantity":2}]}
→ canonical form 相同 → 同一 hash → 同 key 时重放
```

**示例（应判为不同 payload）**
```
{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2}]}
vs quantity=3 → hash 不同 → 409 IDEMPOTENCY_KEY_REUSED
```

---

## 3. 双 scope 命名空间

| scope | 适用端点 | key 来源 | 冲突含义 |
|---|---|---|---|
| `CREATE` | `POST /orders` | `Idempotency-Key` 头 | 同 key 对不同订单请求体 → 409 |
| `PAY` | `POST /orders/{id}/payments/mock` | `Idempotency-Key` 头 | 同 key 对不同 outcome 或不同订单 → 409 |

**决策 `[D]`**：`(scope, key)` 唯一，而非 `key` 全局唯一。
- 理由：客户端常对"创建"与"支付"复用同一业务追踪 ID；全局唯一会造成跨端点误冲突。
- 支付幂等要求"**不同 key 重试也无害**"，因此 key 不是充分条件——状态守卫（03 T4/T5）是第二层必需防护。

> `[U]` 材料未规定 key 是否跨端点共享/是否全局唯一。本决策属工程建议，须写入 ADR 与 README。

---

## 4. 幂等记录生命周期

### 4.1 写入时机（严格顺序）
1. 请求进入 → 校验 key 存在且长度 8..128（否则 400，不写任何东西）。
2. 计算 canonical hash。
3. `SELECT` / `INSERT` 幂等记录，**依赖 DB UNIQUE 约束**处理并发（禁止纯应用层 check-then-act）。
4. 命中分支：
   - hash 相同 → 返回 `response_snapshot`（重放，不进业务）。
   - hash 不同 → 409 `IDEMPOTENCY_KEY_REUSED`，原记录不变。
5. 未命中 → 进入业务事务；**业务成功与幂等记录的最终状态在同一事务提交**。
6. 业务失败（校验/库存不足/冲突）→ 整笔回滚，不留"成功命令"记录；但可留一条 `failed` 记录用于诊断 `[S]`。

### 4.2 存储内容
| 字段 | 用途 |
|---|---|
| `scope`, `idem_key` | 唯一定位 |
| `payload_hash` | 冲突判定 |
| `resource_id` | 关联订单，便于排查 |
| `response_status` + `response_snapshot` | **原响应原样重放**（含 id/orderNumber/createdAt） |
| `request_id` | correlation/tracking ID，贯穿日志 |
| `created_at` | 审计与 TTL 依据 |

### 4.3 生命周期 `[U]`
- 材料未规定 TTL。本工程决策 `[D]`：在作业生命周期内**永久保留**（不自动过期），因为过期后的旧 key 重放会导致重复建单，风险大于存储成本。
- 若生产化，TTL 须与"客户端最长重试窗口"绑定，且过期后需返回明确提示而非静默新建。登记为待确认项。

---

## 5. 与 Tracking ID / 可观测性的关系（回应面试反馈）

- `request_id`（correlation id）**每次 HTTP 请求都不同**，用于串联日志；`idem_key` 是**业务重试标识**，同 retries 保持不变。
- 二者职责不同，不可混用：
  - 日志中同时打印两者 → 能定位"这一组重试属于同一业务意图"。
  - 幂等记录保存 `request_id` → 首次请求的追踪链可回溯。
- 日志**不得**包含 Authorization 头、密码、支付凭据；`idem_key` 与 `request_id` 可安全记录。

---

## 6. 边界与负向事实

| 场景 | 期望 | 依据 |
|---|---|---|
| 同 key 同 payload 并发两次 | 仅一张订单；一个 201，另一个也 201 且原样重放 | UNIQUE 兜底 |
| 同 key 异 payload 并发两次 | 一个成功，另一个 409；原订单内容不变 | hash 比对 |
| 同 key 先失败（校验失败）再成功 | 失败不占用 key 的成功记录；后续可成功 | 回滚不留成功命令 |
| 不同 key 同 payload | **两张不同订单**（key 是幂等维度，payload 不是唯一性约束） | 规范只按 key 幂等 |
| 已 PAID 后不同 key 重试 | 200 APPROVED，no-op | 状态守卫 |
| key 缺失 | 400，不进入任何事务 | schema required |

---

## 7. 测试锚点

- 字段顺序不同 → 重放成功（证明语义级 canonicalization）。
- `quantity` 由 2 改 3 → 409（证明 hash 参与判定）。
- 创建 key 与支付 key 相同 → 互不冲突（证明 scope 隔离）。
- 并发同 key 建单 → 一张订单（证明 UNIQUE 兜底）。
- DB 中直接查 `idempotency_record` 验证字段完整性与原响应字节一致。
