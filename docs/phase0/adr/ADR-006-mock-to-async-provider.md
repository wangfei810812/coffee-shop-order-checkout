# ADR-006 · Mock 支付与向异步 provider 回调的迁移路径

## 状态
`Accepted`（本切片不实现迁移，只记录路径；assignment §7 明确要求讨论该迁移）

## 背景
- assignment §7："the shift from mock payments to asynchronous provider callbacks"是明确的评估项。
- 共享规范 §4：sandbox 或确定性模拟支付足够；不需要真实凭据。
- 与 ADR-001 联动：库存只在 APPROVE 扣，异步化后会出现"钱已捕获但本地库存不足"窗口。

## 决策
本切片：同步 mock，同一事务内完成转移与扣库，**不做**远程调用。
记录迁移路径（供后续实现参考）：
1. 增加状态 `PAYMENT_INITIATED`（或 `PROCESSING`）：建单后发起支付，等待 provider 回调。
2. 回调按 `provider_event_id` 幂等（唯一约束），校验签名，拒绝重放。
3. 回调在事务内：复核状态 → 原子扣库 + 转 PAID + 落已处理事件（outbox 占用第 3 个系统表名额）。
4. 乱序/迟到事件：单调状态机守卫（见 `03-state-machine.md` T5），已 PAID 忽略。
5. 超时/对账：定时任务查 provider 状态补偿。
6. 关键 tradeoff：要么下单前预占库存（引入 reservation + 过期释放 + 新状态），要么接受"已付款但缺货"并用退款补偿——**这正是 ADR-001 在真实世界付出的代价**。

## 备选方案
| 方案 | 优点 | 缺点 |
|---|---|---|
| 同步 mock（本切片） | 单事务、正确性直观、5–8h 可交付 | 不覆盖真实异步语义 |
| 现在就做异步 provider | 更贴近生产 | 需要更多状态、重试、对账，挤占必测项 |

## 代价与后果
- 正面：迁移路径有清晰叙述，对应 assignment §7 的 mock → async provider 要求。
- 负面：本切片不验证异步逻辑，须诚实标注 `NOT_RUN`/`UNKNOWN`，不得声称已实现。
- 明确不做：真实网关、webhook 接收、退款、对账任务。

## 验证方式
- 本切片无对应运行测试；在 `07-expected-results.md` 标 `NOT_RUN`。
- 验证方式是**设计评审**：能画出迁移后状态图并说出幂等键从 `Idempotency-Key` 扩展到 `provider_event_id`。

## 同步点
`03-state-machine.md`、`06-assumptions-unknowns.md` U-08、`02-data-model-er.md` 可选 `event_outbox`。
