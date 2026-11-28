# ADR-004 · 价格快照与目录解耦

## 状态
`Accepted`

## 背景
- 共享规范规则 2：服务端价格快照决定 subtotal/discount/total 于**创建时**。
- assignment §3.4：目录后续变更不得改变订单价格。
- 共享规范规则 1：整数 minor units，禁止浮点。

## 决策
1. 建单时从目录读取当前价/名称，写入 `order_line` 的 `unit_price_minor`、`name_snapshot`，并在 `orders` 写 `currency`、`subtotal/discount/total`。
2. `GET /orders/{id}`、`/receipt`、`/owner/orders` **一律读快照**，不 join `menu_item` 现价重算。
3. 定价逻辑收敛为纯函数（无 IO、无时钟、无随机），便于独立单测。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| 只存 itemId，读取时 join 现价 | 存储小、目录改价自动反映 | 违反规则 2；历史订单价格漂移 | 直接违反规范 |
| 存订单>活动引用，读取时重算促销 | 促销调整可追溯 | 快照不稳定；促销下线后旧单无法解释 | 违反"快照决定" |
| **落行级快照 + 汇总快照** | 稳定、可审计、易测试 | 冗余存储；改价后新旧单不一致（视为特性） | **选用** |

## 代价与后果
- 正面：目录改价不影响历史订单；对账/小票可复现；定价可纯函数化。
- 负面：存储冗余；需在 README 解释"为何历史价格与当前菜单不同不是 bug"。
- 明确不做：价格重算 API、促销追溯重放。

## 验证方式
- O01：2C+1Cr → 1250/100/1150。
- 独立期望结果：建单后修改 `menu_item.price_minor`，再 GET 旧订单与 receipt，断言所有金额与 `name_snapshot` 不变。
- DB 断言：`order_line.unit_price_minor` 类型与值正确；`subtotal - discount = total`。

## 同步点
`02-data-model-er.md` §3.1、`04-invariants.md` P-1..P-7、`07-expected-results.md` O01 + 改价后读旧单。
