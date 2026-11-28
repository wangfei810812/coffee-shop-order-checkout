# 04 · 不变量清单

> Phase 0 工件 · 每条不变量 = 业务事实 + 强制点 + 验证用例
> "强制点"指由谁保证：DB 约束 / 事务代码 / 领域逻辑 / 应用校验。讨论时须能逐条说出"这条靠什么兜住"。

---

## 1. 金额与定价（P 系列）

| ID | 不变量 | 来源 | 强制点 | 验证 |
|---|---|---|---|---|
| P-1 | 所有金额非负整数 minor units；禁止浮点 | 规范规则 1 | 类型系统（long/int）+ DB CHECK `>= 0` | O01 |
| P-2 | `lineTotal = unitPrice × quantity` | 规范规则 2 | 定价纯函数，创建时一次算定 | O01 |
| P-3 | `subtotal = Σ lineTotal` | 规范规则 2 | 定价纯函数 | O01 |
| P-4 | `discount = Σ over offers [min(qtyA,qtyB) × (priceA+priceB−bundlePrice)]` | 规范规则 3 | 定价纯函数 | O01 |
| P-5 | 每个商品单元最多被一次活动折扣（seed 无重叠） | 规范规则 3 | 单活动 + min 公式；重叠场景配置期拒绝（见 06 `[U]`） | O01 + 单测边界 |
| P-6 | `total = subtotal − discount` 且 `>= 0` | 规范规则 1/2 | 定价纯函数 + DB CHECK | O01 |
| P-7 | 价格快照：创建后目录改价不影响订单任何金额或名称 | 规范规则 2 | order_line 快照字段；GET/小票只读快照 | 改价后 GET 旧单断言不变 |

**定价期望结果锚点**：2×Cappuccino(450) + 1×Croissant(350) → subtotal **1250**；`min(2,1)=1` 对 × (450+350−700=100) → discount **100**；total **1150**。

---

## 2. 库存（S 系列）

| ID | 不变量 | 来源 | 强制点 | 验证 |
|---|---|---|---|---|
| S-1 | `available_stock >= 0` 恒成立 | 规范规则 5 | **DB CHECK 硬约束**（最后防线） | O07 |
| S-2 | 建单不扣库 | 规范规则 4/5 | 建单事务只写 orders/lines | O05 |
| S-3 | APPROVE 时每商品恰好扣减 `quantity`，一次 | 规范规则 5 | 条件更新 `WHERE stock>=qty` + 受影响行数=1 | O06/O07 |
| S-4 | DECLINE 不扣库 | 规范规则 4 | T3 无库存写 | O05 |
| S-5 | 已 PAID 后任何重试不二次扣库 | 规范规则 6 | 状态守卫 T4/T5 + 幂等重放 | O06 |
| S-6 | 库存不足 → 整笔回滚，无半条扣减 | 规范规则 5 | 单事务 + 条件更新失败抛错 | O07 |
| S-7 | 扣库与 `status=PAID` 在同一事务提交 | 规范规则 5 | 事务边界 ADR-002 | O06/O07 |

---

## 3. 状态与版本（T 系列，详见 `03-state-machine.md`）

| ID | 不变量 | 强制点 | 验证 |
|---|---|---|---|
| T-1 | `PENDING_PAYMENT` / `PAID` 两态，无第三态 | enum + DB CHECK | O05/O06 |
| T-2 | `status=PAID ⟺ paid_at != NULL` | DB CHECK | O06 |
| T-3 | `version` 在建单为 0，首次成功 APPROVE 恰好 +1 | 事务内 `version = version + 1` | O06 |
| T-4 | 重放/DECLINE/冲突不改变 `version` | 前置命中直接返回，不进事务 | O06/O10 |
| T-5 | 单调：无 `PAID → PENDING` 出边 | 状态守卫 | O06 retry |
| T-6 | 小票仅 PAID 可读 | 领域守卫 + 409 | O09 |

---

## 4. 幂等与冲突（I 系列）

| ID | 不变量 | 来源 | 强制点 | 验证 |
|---|---|---|---|---|
| I-1 | `(scope, idem_key)` 全局唯一 | 规范规则 6 | **DB UNIQUE 约束**（并发兜底，非应用层 check-then-act） | O03/O04 |
| I-2 | 同 key 同规范化 payload → 一份订单 + 原响应原样重放 | 规范规则 6 | hash 比对 + `response_snapshot` | O03 |
| I-3 | 同 key 异规范化 payload → 409，原记录与订单不变 | 规范规则 6 | hash 不等即冲突，不覆盖 | O04 |
| I-4 | 规范化必须是语义级（字段排序/空白/数字），不是字节级 | 工程决策 | canonicalization 算法（见 05） | 单测：字段顺序不同仍重放 |
| I-5 | CREATE 与 PAY 为不同 scope，互不干扰 | `[D]` | 复合键含 scope | O03/O06 |
| I-6 | 幂等命中发生在任何业务写之前 | 工程决策 | 控制器前拦截/领域入口前置 | O03/O04 |
| I-7 | 响应重放含原始 `id`/`orderNumber`/`createdAt` | 规范规则 6"consistent original response" | 存整份 JSON | O03 |

---

## 5. 校验与错误（V 系列）

| ID | 不变量 | 来源 | 强制点 | 验证 |
|---|---|---|---|---|
| V-1 | 非法请求 4xx 且**零持久化副作用** | assignment §3.3 | 校验在事务写之前；失败整笔回滚 | O02 |
| V-2 | 错误码稳定、机器可读、写入契约 | 规范规则 1/fixtures | `01-contract-matrix.md` 注册表 | 契约测试 |
| V-3 | 业务失败绝不映射 500 | 专家约束 | 异常→错误码集中映射 | O02/O07 |
| V-4 | `customerName` 1..80；`quantity` 1..20；`items` ≥1 | OpenAPI schema | 边界校验 | O02 |
| V-5 | 未知/下架 itemId 4xx（422）不落单 | assignment §3.3 | 目录查询 + `available` 标志 | O02 |

---

## 6. 安全与队列（A 系列）

| ID | 不变量 | 来源 | 强制点 | 验证 |
|---|---|---|---|---|
| A-1 | Owner 端点未认证 401 + `WWW-Authenticate` | OpenAPI | 认证前置 | O08 |
| A-2 | 密码不明文存储 | 规范规则 8 | bcrypt/argon2 哈希 | 代码审阅 + DB 断言 |
| A-3 | 凭据不进日志（含 Authorization 头） | 规范规则 8 | 日志脱敏过滤器 | 日志断言 |
| A-4 | owner 队列仅 PAID | assignment §2 | SQL `WHERE status='PAID'` | O08 |
| A-5 | 队列按 `paid_at ASC, order_number ASC` 稳定排序 | 规范规则 7 | SQL ORDER BY + 唯一 tie-breaker | O08 |
| A-6 | 客户端点不暴露 owner 凭据/特权操作 | 规范规则 8 | 路由分层 | O08 |

---

## 7. 不变量 → 用例覆盖矩阵

| 用例 | 覆盖的不变量 |
|---|---|
| O01 定价 | P-1..P-6 |
| O02 非法输入 | V-1..V-5, I-1 |
| O03 同 key 重放 | I-1,I-2,I-5,I-6,I-7 |
| O04 同 key 异 payload | I-1,I-3,I-6 |
| O05 拒付 | S-2,S-4,T-1,T-4 |
| O06 支付+重试 | S-3,S-5,S-7,T-2,T-3,T-4,T-5,I-5 |
| O07 竞态 | S-1,S-6,S-7,T-6 |
| O08 owner | A-1..A-6 |
| O09 未付小票 | T-6 |
| O10 支付 key 冲突 | I-1,I-3,T-4 |
| 改价后读旧单 | P-7 |
