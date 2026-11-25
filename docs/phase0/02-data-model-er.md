# 02 · 数据模型：ER 图、字段与约束

> Phase 0 工件 · 逻辑模型，物理 DDL 与具体数据库在 Phase 1/3 决定
> 预算：≤5 业务表 + ≤3 系统表（专家支持范围约束）。当前用 5 + 2，第三个系统表保留给可选扩展。

---

## 1. ER 图

```mermaid
erDiagram
    CATEGORY ||--o{ MENU_ITEM : "contains"
    ORDERS   ||--|{ ORDER_LINE : "has 1..n"
    MENU_ITEM ||--o{ ORDER_LINE : "snapshotted as (logical, not live FK)"
    MENU_ITEM ||--o| COMBO_OFFER : "firstItemId"
    MENU_ITEM ||--o| COMBO_OFFER : "secondItemId"

    CATEGORY {
        string id PK "beverages / bakery"
        string name "Beverages / Bakery"
    }
    MENU_ITEM {
        string id PK "cappuccino / croissant / cookie"
        string category_id FK
        string name
        int64  price_minor ">= 0; minor units"
        string currency "3 chars"
        int    available_stock ">= 0; authoritative at APPROVE"
        bool   available "sellable flag"
        int    version "optimistic guard, optional"
    }
    COMBO_OFFER {
        string id PK "coffee-pastry"
        string name
        string first_item_id FK
        string second_item_id FK
        int64  bundle_price_minor ">= 0"
        bool   active
    }
    ORDERS {
        uuid   id PK
        string order_number UK "C-1001; unique, monotonic"
        string customer_name "1..80"
        string status "PENDING_PAYMENT | PAID"
        string currency "snapshot of shop currency"
        int64  subtotal_minor ">= 0"
        int64  discount_minor ">= 0"
        int64  total_minor "= subtotal - discount"
        int    version "increments once per successful transition"
        instant created_at
        instant paid_at "nullable; set iff PAID"
    }
    ORDER_LINE {
        uuid   id PK
        uuid   order_id FK
        string item_id "logical ref; NOT live FK"
        string name_snapshot "frozen at creation"
        int64  unit_price_minor "frozen at creation"
        int    quantity "1..20"
        int64  line_total_minor "= unit_price * quantity"
    }
    IDEMPOTENCY_RECORD {
        string scope "CREATE | PAY"
        string idem_key "8..128"
        string payload_hash "SHA-256 of canonical form"
        string resource_id "order id; nullable on early failure"
        int    response_status "201 | 200 | 409 ..."
        json   response_snapshot "original JSON for replay"
        instant created_at
        uuid   request_id "correlation id, for observability"
    }
    OWNER_ACCOUNT {
        string id PK
        string username UK
        string password_hash "bcrypt/argon2; never plaintext"
        instant created_at
    }
```

> `MENU_ITEM → ORDER_LINE` 是**逻辑引用**：订单行保存 `item_id` 但价格与名称全部快照，读取时不 join 目录重算。物理上是否建外键由 Phase 3 决定，但**禁止**用外键级联更新价格（会破坏快照不变量）。

---

## 2. 表清单与预算

| # | 表 | 类型 | 行数预期 | 说明 |
|---|---|---|---|---|
| 1 | `category` | 业务 | 2 | 种子固定 |
| 2 | `menu_item` | 业务 | 3 | 含库存，是并发写热点 |
| 3 | `combo_offer` | 业务 | 1 | 种子无重叠活动 |
| 4 | `orders` | 业务 | 增长 | 订单聚合根 |
| 5 | `order_line` | 业务 | 每单 1..n | 价格快照载体 |
| 6 | `idempotency_record` | 系统 | 增长 | `(scope, idem_key)` 唯一 |
| 7 | `owner_account` | 系统 | 1 | demo 凭据，哈希存储 |
| — | `event_outbox` | `[S]` 可选 | — | 仅当扩展"richer audit logs"或迁移异步回调时启用，将占用第 3 个系统表名额 |

---

## 3. 字段级约束（独立于具体 DDL）

### 3.1 金额与单位
- 所有 `*_minor` 为**整数**（int64），`>= 0`；禁止 `float`/`double`/`DECIMAL` 浮点语义。
- `currency` 定长 3 字符；全库单一币种，订单存快照。
- `line_total_minor = unit_price_minor × quantity`（整数乘法，注意 int64 溢出上界：20 × 合理单价远低于上限）。
- `total_minor = subtotal_minor − discount_minor`，且 `subtotal >= discount >= 0`。

### 3.2 库存
- `available_stock >= 0` 为 **DB CHECK 硬约束**，作为最后防线：即使应用锁失效也不出现负库存。
- APPROVE 时用条件更新 `UPDATE ... SET available_stock = available_stock - ? WHERE id = ? AND available_stock >= ?`，受影响行数必须为 1。
- 建单期只读库存做 advisory 校验，不写库存。

### 3.3 订单状态
- `status ∈ {PENDING_PAYMENT, PAID}`。
- `CHECK ((status = 'PAID' AND paid_at IS NOT NULL) OR (status = 'PENDING_PAYMENT' AND paid_at IS NULL))`。
- `version` 初始 0，**每次成功状态转移恰好 +1**；DECLINE 与幂等重放不增加。
- `order_number` 唯一；生成策略见 `06-assumptions-unknowns.md` `[U]`。

### 3.4 幂等记录
- `UNIQUE(scope, idem_key)`；复合主键亦可。
- `payload_hash` 是 **canonical form 的 SHA-256**，不是原始字节哈希（规则见 `05-idempotency-canonicalization.md`）。
- `response_snapshot` 保存**首次成功响应原 JSON**，重放时原样返回（含 `id`、`orderNumber`、`createdAt`）。
- 冲突（同 key 异 hash）时**不覆盖**原记录，返回 409。

### 3.5 订单行
- `UNIQUE(order_id, item_id)` `[D]`：重复行拒绝而非合并（对应 `DUPLICATE_ORDER_LINE`），登记为 `[U]` 待确认。
- `quantity` 1..20（与 OpenAPI 一致）。

---

## 4. 索引意图（Phase 3 落地）

| 索引 | 列 | 服务查询 | 理由 |
|---|---|---|---|
| `uk_order_number` | `orders(order_number)` | 唯一性 + owner 队列 tie-breaker | 唯一约束即索引 |
| `idx_orders_paid_queue` | `orders(status, paid_at, order_number)` | `GET /owner/orders` | 覆盖过滤+排序，避免 filesort |
| `uk_idem` | `idempotency_record(scope, idem_key)` | 幂等查找 | 唯一约束，并发安全 |
| `pk_order_line` | `order_line(order_id)` | 按订单取行 | 外键索引 |
| `pk_menu_item` | `menu_item(id)` | 定价与库存锁 | 主键 |

---

## 5. 并发与隔离注记（写入 Phase 3 设计）

- APPROVE 事务内**固定加锁顺序**：先 `orders` 行，再 `menu_item` 行（按 item_id 字典序），避免交叉死锁。
- 隔离级别候选 `READ_COMMITTED` + 行锁；`REPEATABLE_READ` 的 gap lock 行为依数据库而异，需在 Phase 3 实测后定。
- 订单与库存同库同事务，是本切片能"原子扣库"的前提；若未来拆微服务则需 saga + outbox（ADR-006）。

---

## 6. 待确认项登记（不在本阶段猜测）

| ID | 项 | 标注 | 默认处理（仅用于推进，非业务事实） |
|---|---|---|---|
| D-01 | `order_number` 生成方式（序列 vs 计数器表 vs `MAX+1`） | `[U]` | 暂用 DB 序列；**禁止** `MAX+1` 并发实现 |
| D-02 | 重复 `itemId` 合并还是拒绝 | `[U]` | 拒绝 422 |
| D-03 | `event_outbox` 是否启用 | `[S]` | 不启用，保持 5+2 预算 |
| D-04 | `version` 是否物理落列 | `[D]` | 落列，便于乐观锁备选与独立核对 |
