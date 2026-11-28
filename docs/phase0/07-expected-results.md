# 07 · 独立期望结果（Expected results）

> Phase 0 工件 · 每个用例 = 精确输入 + HTTP 期望 + **独立闭库重开后的 DB 断言**
> 期望结果先于实现写下；后续测试必须对齐这些值，不允许为了让测试变绿而改预期。
>
> **编号约定**：`O01`–`O11` 为期望结果编号，`O` 取 Outcome（期望结果），与数据库产品无关。
> **执行约定**：种子为 Cappuccino 450/10、Croissant 350/8、Cookie 250/12；bundle 700；币种 USD。
> 所有断言用整数 minor units 与 UTC 时间；`typeof` 检查金额字段为整数而非浮点。
> `request_id` 为每次请求的 correlation id；`Idempotency-Key` 长度 8..128。

---

## O01 · 定价示例

**前置**：种子库存未变。

**请求**
```
POST /api/v1/orders
Idempotency-Key: pricing-case-01
{"customerName":"Alex","items":[
  {"itemId":"cappuccino","quantity":2},
  {"itemId":"croissant","quantity":1}]}
```

**HTTP 期望**
- `201`；`status=PENDING_PAYMENT`；`currency=USD`
- `lines.length=2`；cappuccino 行 `unitPriceMinor=450, quantity=2, lineTotalMinor=900`；croissant 行 `350, 1, 350`
- `subtotalMinor=1250`；`discountMinor=100`；`totalMinor=1150`
- `paidAt=null`；`orderNumber` 匹配 `^C-\d+$`；`id` 为合法 UUID
- 所有金额字段 JSON 类型为 integer（非 string、非 float）

**DB 断言（闭库重开）**
- `orders` 行数 +1；`status='PENDING_PAYMENT'`；`paid_at IS NULL`；`version=0`
- `order_line` 行数 +2；`name_snapshot`/`unit_price_minor` 已落
- `menu_item.available_stock` **不变**（建单不扣库）
- `idempotency_record` 有 `(CREATE, 'pricing-case-01')`，`response_snapshot` 与响应体一致

**改价后读旧单期望结果**：将 `cappuccino.price_minor` 改为 999 后再 `GET /orders/{id}` 与 `/receipt`（支付后），金额与名称仍为 450/900/1250/100/1150 —— 证明 P-7。

---

## O02 · 非法数量 / 未知商品

**请求 A**（数量越界）
```
POST /api/v1/orders
Idempotency-Key: invalid-qty-01
{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":21}]}
```
**请求 B**（未知 itemId）
```
POST /api/v1/orders
Idempotency-Key: invalid-item-01
{"customerName":"Alex","items":[{"itemId":"latte","quantity":1}]}
```
**请求 C**（空购物车）：`items: []`；**请求 D**：`customerName: ""`。

**HTTP 期望**
- A → `400 VALIDATION_ERROR`
- B → `422 UNSUPPORTED_ITEM`
- C/D → `400 VALIDATION_ERROR`

**DB 断言**：四次请求后 `orders` 行数**不变**；`order_line` 行数不变；库存不变；无成功幂等记录。证明 V-1（零副作用）。

---

## O03 · 同 key 同 payload 重放

**请求**：连续两次 `POST /orders`，`Idempotency-Key: idem-same-01`，完全相同的 body（Alex, 2×cappuccino + 1×croissant）。第二次可用**键顺序不同但语义相同**的 JSON 以验证 canonicalization。

**HTTP 期望**
- 两次均 `201`。
- 两次响应体**逐字段一致**：`id`、`orderNumber`、`createdAt`、`lines`、所有金额、`paidAt=null` 完全相同。

**DB 断言**
- `orders` 行数**仅 +1**；`order_line` 仅 +2。
- `idempotency_record` 仅一条 `(CREATE,'idem-same-01')`，`payload_hash` 相同，`response_snapshot` 字节一致。

---

## O04 · 同 key 异 payload 冲突

**请求**：第一次 `Idempotency-Key: idem-conflict-01` + 2×cappuccino；第二次同 key + **3×cappuccino**。

**HTTP 期望**
- 第一次 `201`；第二次 `409 IDEMPOTENCY_KEY_REUSED`，`message` 与 fixtures 一致（"Key has already been used with a different request body."）。

**DB 断言**
- `orders` 仅 +1，且该订单 `lines[0].quantity=2`（**原订单未被覆盖**）。
- `idempotency_record` 仅一条，`response_snapshot` 仍是第一次的响应。

---

## O05 · 拒付（declined）

**前置**：由 O01 创建一个 PENDING 订单（记 `id`），初始库存 cappuccino=10、croissant=8。

**请求**
```
POST /api/v1/orders/{id}/payments/mock
Idempotency-Key: decline-case-01
{"outcome":"DECLINE"}
```

**HTTP 期望**
- `200`；`outcome=DECLINED`；`order.status=PENDING_PAYMENT`；`order.paidAt=null`；金额不变。

**DB 断言**
- 库存：cappuccino=10、croissant=8（**未扣**）；`orders.status='PENDING_PAYMENT'`、`paid_at IS NULL`、`version=0`。
- `GET /orders/{id}/receipt` → `409 ORDER_NOT_PAID`，消息与 fixtures 一致。

---

## O06 · 成功支付与重试（含不同 key）

**前置**：PENDING 订单，库存 cappuccino=10、croissant=8。

**请求序列**
1. `POST .../payments/mock`，`Idempotency-Key: pay-success-01`，`{"outcome":"APPROVE"}` → `200 APPROVED`，`status=PAID`，`paidAt` 非空（UTC）。
2. 同 key、同 body 重试 → `200 APPROVED`，响应与第 1 次一致。
3. **不同 key** `pay-success-02`，同 body（APPROVE）→ 仍 `200 APPROVED`，`status=PAID`。
4. **不同 key** `pay-success-03`，`{"outcome":"DECLINE"}` → 仍 `200 APPROVED`，`status=PAID`（**不得回退**，对应 T5/U-14）。

**DB 断言（全部完成后闭库重开）**
- 库存恰好减一次：cappuccino=8、croissant=7（2 与 1）。
- `orders.status='PAID'`；`paid_at` 非空且等于第 1 次的值（后三次未改写）；`version=1`（**恰好 +1**）。
- `idempotency_record` 中 `(PAY,'pay-success-01')` 有响应快照；第 3/4 次由状态守卫处理，不产生新的 PAID 转移。
- `GET /receipt` → `200`，`orderNumber`/`paidAt`/金额与订单快照一致。

---

## O07 · 最后一杯竞态（事务测试）

**前置**：构造库存 cappuccino=1、croissant=0 的场景（如直接改种子或选 cookie=1）；创建两个 PENDING 订单各要 1 件该商品。

**并发**：用屏障（CyclicBarrier/CountDownLatch，**禁止 Thread.sleep**）让两个 `APPROVE` 同时发出。

**HTTP 期望**
- 恰好一个 `200 APPROVED`；另一个 `409 INSUFFICIENT_STOCK`。
- 不允许两个都 200；不允许 500。

**DB 断言**
- 库存 = 0，**无负数**（`CHECK` 约束存在且未被触发为异常）。
- 恰好一个订单 `PAID` / `version=1` / `paid_at` 非空；另一个仍 `PENDING_PAYMENT` / `version=0`。
- 无半条状态：不存在"库存已扣但订单仍 PENDING"或反之。

---

## O08 · Owner 队列与访问控制

**请求 A**：无认证 `GET /owner/orders` → `401`，含 `WWW-Authenticate` 头，body `code=UNAUTHORIZED`。
**请求 B**：错误密码 → `401`。
**请求 C**：正确凭据（demo env）→ `200`，`orders[]`。
**请求 D**：`?status=PAID` → `200`；`?status=PENDING_PAYMENT` → `400 VALIDATION_ERROR`（U-13）。

**排序期望结果**：构造三笔已付订单，`paidAt` 分别为 t1、t2、t2（其中两笔同秒）。期望顺序 = `paidAt ASC, orderNumber ASC`，即 t1 在前，t2 两笔按 `C-100x` 编号升序稳定排列。

**DB 断言**
- 队列中每笔 `status='PAID'` 且 `paid_at IS NOT NULL`（**无 PENDING 泄漏**）。
- `owner_account.password_hash` 非明文、不等于原密码；日志文件中不出现 Authorization 头或密码（日志断言）。

---

## O09 · 未支付取小票（负向）

**前置**：PENDING 订单。
`GET /orders/{id}/receipt` → `409 ORDER_NOT_PAID`，消息与 fixtures 一致。
**DB 断言**：无小票实体写入（本工程派生视图）；订单状态不变。

---

## O10 · 支付同 key 异 outcome 冲突

**前置**：PAID 订单。
1. `Idempotency-Key: pay-conflict-01` + `APPROVE` → `200 APPROVED`。
2. 同 key + `DECLINE` → `409 IDEMPOTENCY_KEY_REUSED`。
**DB 断言**：订单仍 PAID，`version=1`；库存不变；幂等记录原样。

---

## O11 · 建单期库存不足（advisory，对应 U-09）

**前置**：cappuccino 库存=1。
`POST /orders` 要 2 件 → `409 INSUFFICIENT_STOCK`。
**DB 断言**：不落单、不扣库。若后续补货至 2，同 key 不同 payload 可成功（失败不占用成功记录）。

---

## 覆盖对照（assignment §4 八条必测）

| 必测项 | 期望结果用例 |
|---|---|
| Pricing example | O01 |
| Invalid quantity / item | O02 |
| Duplicate create / same key | O03 |
| Duplicate key / different payload | O04 |
| Declined payment | O05 + O09 |
| Successful payment / retry | O06 + O10 |
| Last-item race / transaction test | O07 |
| Owner queue and access | O08 |

---

## 明确 NOT_RUN / UNKNOWN（不得冒充已测）

| 项 | 状态 | 原因 |
|---|---|---|
| 真实支付网关 / webhook / 退款 / 对账 | `NOT_RUN` | 范围排除，见 ADR-006 |
| 多实例时钟漂移与跨实例并发 | `NOT_RUN` | 单进程假设 |
| TTL 过期后幂等重放行为 | `UNKNOWN` | U-01 未定 |
| 重叠促销分配 | `UNKNOWN` | U-04 未定，配置期禁止 |
| 并发压力/吞吐基准 | `NOT_RUN` | 范围排除 |
| 前端 UI / 日报 / 目录管理 | `NOT_RUN` | 范围排除 |
