# ADR-008 · 小票作为派生视图，不建独立实体表

## 状态
`Accepted`

## 背景
- OpenAPI 有 `Receipt` schema；assignment §2 要求 `GET /orders/{id}/receipt` 仅对 PAID 返回 order number 与 payment timestamp。
- UNKNOWN U-11：材料未规定是否需要独立小票表/独立编号。
- 表预算：≤5 业务表 + ≤3 系统表，当前 5+2，第三名额预留给事件表。

## 决策
小票由 `orders` + `order_line` 快照 + `paid_at` **派生**，不建独立表；响应体严格按 `Receipt` schema 组装。领域守卫：仅 `status=PAID` 可读，否则 409 `ORDER_NOT_PAID`。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| 独立 `receipt` 表，APPROVE 时生成 | 可加小票号、支持重打印/追溯 | 多一张表占满预算；与订单快照重复；本切片无重打印需求 | 收益小于成本 |
| **派生视图** | 数据单一来源；不会与订单快照漂移；省表 | 无独立小票号；无法表达"作废/重发"状态 | **选用**；未来需要时再建表并 Supersede 本 ADR |

## 代价与后果
- 正面：小票金额天然等于订单快照；不会出现"订单改了小票没改"的不一致。
- 负面：不支持独立小票编号、重打印、作废等生命周期；若讨论明确要求则需迁移。
- 明确不做：小票持久化实体、PDF 生成、邮件发送。

## 验证方式
- O09（未付取小票 409）、O06 末步（PAID 后 200，字段与订单快照一致）。
- DB 断言：请求小票前后表数量不变。

## 同步点
`01-contract-matrix.md` E5、`02-data-model-er.md` 表清单 U-11、`06-assumptions-unknowns.md` U-11、`07-expected-results.md` O06/O09。
