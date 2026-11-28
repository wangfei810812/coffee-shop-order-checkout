# ADR-002 · 并发控制与事务边界

## 状态
`Accepted`

## 背景
- 共享规范规则 5：APPROVE 原子校验库存、恰好扣一次、转 PAID。
- assignment §4："Last-item race ... at most one contested purchase succeeds; no negative inventory."
- 预算：单进程、嵌入式或单库事务，不做分布式事务/并发压测。

## 决策
1. APPROVE 的"查库存 + 扣库 + 转 PAID + 落幂等记录"在**一个数据库事务**内完成。
2. 用**悲观行锁**：先锁 `orders` 目标行，再按 `item_id` 字典序锁 `menu_item` 行（固定顺序防死锁）。
3. 扣库用条件更新 `UPDATE ... WHERE id=? AND available_stock>=?`，受影响行数必须为 1，否则整笔回滚。
4. `CHECK(available_stock >= 0)` 作为 DB 最后防线。
5. `version` 在事务内 `+1`，用于独立核对"恰好一次转移"。
6. 隔离级别：`READ_COMMITTED` + 行锁起步；Phase 3 实测定稿（若数据库默认 `REPEATABLE_READ` 的 gap lock 造成额外阻塞，再评估）。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| 乐观锁（version CAS + 重试） | 低冲突下吞吐高 | 需重试循环；高冲突饥饿；竞态测试更难确定性复现 | 单店并发量小，正确性优先 |
| `SERIALIZABLE` 全局 | 实现最简单 | 吞吐显著下降；可能大量重试/超时 | 过度 |
| 应用层 `synchronized` | 零 DB 特性依赖 | 多实例失效；与单进程假设耦合过紧 | 不如 DB 锁可靠 |
| **悲观行锁 + 条件更新 + DB CHECK** | 正确性直观、可解释、可测试 | 锁竞争下等待；需固定加锁顺序 | **选用** |

## 代价与后果
- 正面：最后一杯竞态有确定解；DB CHECK 兜底即使应用 bug 也无负库存；讨论可画出清晰时序。
- 负面：高并发下吞吐下降；须处理死锁/等待超时；不可跨服务扩展（拆服务需 saga/outbox，见 ADR-006）。
- 明确不做：分布式事务、并发压测、多实例扩展验证。

## 验证方式
- O07：两个并发 APPROVE 竞争同一最后库存 → 至多一个 200，另一个 409 `INSUFFICIENT_STOCK`；DB 中 stock=0，无负数。
- O06：独立闭库重开核对 `orders.version=1`、`status=PAID`、库存恰好减一次。
- 反向：临时移除 DB CHECK 后测试仍能通过应用逻辑，但架构审阅记录"失去最后防线"——用于答辩说明为何保留。

## 同步点
`02-data-model-er.md` §3.2/§5、`03-state-machine.md` T2/T6、`04-invariants.md` S-1/S-6/S-7、`07-expected-results.md` O06/O07。
