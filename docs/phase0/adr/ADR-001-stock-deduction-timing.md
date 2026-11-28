# ADR-001 · 库存扣减时机：只在 APPROVE，不在建单

## 状态
`Accepted`

## 背景
- 共享规范规则 4：DECLINE 后订单保持 PENDING 且允许再付；规则 5：APPROVE 时**原子**校验库存并扣减。
- assignment §3.7：declines 必须是 non-destructive。
- UNKNOWN：U-09（建单期是否校验库存）。

## 决策
库存扣减发生在 `APPROVE` 事务内；建单只做 **advisory** 库存读取（不足返回 409，不写库存），权威校验在 APPROVE 的锁内完成。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| 建单时预占库存 | 用户早知道缺货；异步支付安全 | 需 reservation 状态+过期释放；DECLINE 后要归还，破坏"非破坏性"语义；多出状态与不一致风险 | 时间盒内引入新状态与补偿，收益小于复杂度 |
| 完全不检查，只在 APPROVE 检查 | 最简单；无过期逻辑 | 用户到最后一刻才知道缺货 | 建单期做无副作用的快速失败，体验更好 |
| **建单 advisory + APPROVE authoritative** | 体验与正确性兼顾；两层职责清晰 | 两次检查，需解释为何不冲突 | **选用** |

## 代价与后果
- 正面：DECLINE 天然非破坏性；无预留状态；状态机保持两态。
- 负面：真实异步支付回调时存在"钱已捕获但本地库存不足"窗口 → 需预占或对账（见 ADR-006，本切片不实现）。
- 明确不做：库存预留、BOM、过期释放。

## 验证方式
- O05（DECLINE 后库存不变）、O06（APPROVE 恰好扣一次）、O07（竞态至多一个成功、无负库存）。
- 独立 DB 断言：`menu_item.available_stock` 在建单后不变；APPROVE 后恰好减少 `quantity`。

## 同步点
`01-contract-matrix.md` E2/E4、`04-invariants.md` S-2/S-3、`03-state-machine.md` T1/T2/T6、`07-expected-results.md` O05/O06/O07。
