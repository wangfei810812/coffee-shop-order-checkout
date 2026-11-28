# ADR-003 · 幂等作用域、响应重放与状态守卫

## 状态
`Accepted`

## 背景
- 共享规范规则 6 + fixtures：同 key 同 payload 不重复建单/扣库；异 payload 冲突。
- assignment §3.6：支付重试即使换 key 也无害。
- UNKNOWN：U-01（TTL）、U-02（相同定义）、U-03（跨端点唯一）。

## 决策
1. 幂等键按 `(scope, key)` 唯一，`scope ∈ {CREATE, PAY}`。
2. "相同 payload" = 语义级 canonical form 的 SHA-256 相同（算法见 `05-idempotency-canonicalization.md`）。
3. 首次成功时保存**整份响应 JSON**；命中同 key 同 hash 时原样重放（含 id/orderNumber/createdAt）。
4. 同 key 异 hash → 409 `IDEMPOTENCY_KEY_REUSED`，**不覆盖**原记录。
5. 支付侧两层防护：`(PAY,key)` 重放 + `status==PAID` 状态守卫（换 key 也 no-op）。
6. 并发靠 DB UNIQUE 约束兜底，禁止应用层 check-then-act。
7. 本作业期内不设 TTL。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| key 全局唯一 | 实现简单 | 客户端复用追踪 ID 跨端点时误冲突 | scope 隔离更贴合 API 现实 |
| 字节级 payload 比较 | 零算法成本 | 键顺序/空白差异误判冲突，破坏兼容性 | 语义级是正确抽象 |
| 只存订单 id，重放时重算响应 | 存储小 | 目录改价/时间变化会让重放内容漂移 | 必须存快照字节 |
| 仅靠 key 幂等 | 少一层 | 换 key 重试会二次扣库，违反规则 6 | 状态守卫不可省 |

## 代价与后果
- 正面：建单与支付互不干扰；重放字节稳定；并发安全有 DB 兜底。
- 负面：多一张系统表；canonicalization 需仔细测试；TTL 缺失导致存储增长（作业期内可接受）。
- 明确不做：跨 scope 自动关联、幂等键过期自动清理。

## 验证方式
- O03（同 key 重放原响应字节一致）、O04（异 payload 409 且原单不变）、O06（不同 key 支付重试不二次扣库）、O10（支付 key 冲突）。
- 单测：JSON 键顺序不同但语义相同 → 命中重放；`quantity` 2→3 → 409。
- DB 断言：`idempotency_record` 中 `response_snapshot` 与首次响应逐字节一致。

## 同步点
`01-contract-matrix.md` E2/E4、`04-invariants.md` I-1..I-7、`05-idempotency-canonicalization.md`、`07-expected-results.md` O03/O04/O06/O10。
