# 01 · 契约矩阵与错误码注册表

> Phase 0 工件 · 语言无关 · 写码前锁定
>
> **标注约定**（全文通用）：
> `[F]` = 来自四份材料的原文事实，可定位到来源；
> `[D]` = 本工程做出的决策，有代价，可由 ADR 追溯；
> `[S]` = 建议/可选扩展，不属于最低交付；
> `[U]` = UNKNOWN，材料未规定，**不擅自补默认值**，须在 `06-assumptions-unknowns.md` 登记。

---

## 1. 来源与权威层级

| 层级 | 文件 | 作用 |
|---|---|---|
| 1（最高） | `docs/reqs/01_Shared_Coffee_Shop_Specification_v1_1.docx` | 规范性业务规则，规则 1–8 为硬约束 |
| 2 | `docs/reqs/04_Backend_Engineer_Senior_Assignment.docx` | 本次角色范围、必备 API、八条最小验收、提交物 |
| 3 | `docs/reqs/openapi-draft.yaml` | HTTP 码、schema、参数约束、示例 |
| 4 | `docs/reqs/reference_fixtures.json` | 示例值与错误码文案；**样例不构成唯一性/必填证明** |

冲突处理：层级高者胜；层级低者只能补充不能篡改。所有偏离 OpenAPI 的地方必须在此登记并写入 README。

---

## 2. 六个端点的完整契约矩阵

### E1 · `GET /api/v1/menu`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | 无 | `[F]` assignment §2 |
| 请求参数 | 无 | `[F]` openapi L15–25 |
| 成功 | `200` + `Menu` | `[F]` |
| 错误 | 材料未列错误码；实现时 5xx 统一 `INTERNAL_ERROR`（仅兜底，不得用于业务失败） | `[D]` |
| 响应体 | `currency`, `categories[]`, `items[]`, `comboOffers[]` 四个必填 | `[F]` openapi L206–219 |
| 业务要点 | 仅返回 `available=true` 的可售项；库存取实时值；仅 `active=true` 的活动 | `[F]` assignment §2 "sellable items ... active 1+1 offers" |
| 稳定性 | 顺序需稳定（建议按 id 升序），便于契约测试比对 | `[D]` |

### E2 · `POST /api/v1/orders`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | 无 | `[F]` |
| 请求头 | `Idempotency-Key` **必填**，字符串，长度 8–128 | `[F]` openapi L139–147 |
| 请求体 | `CreateOrderRequest`：`customerName`(1–80) + `items[]`(minItems 1)，每项 `itemId` + `quantity`(1–20) | `[F]` openapi L220–233 |
| 成功 | `201` + `Order`（新建 **或** 同 key 同 payload 重放原响应） | `[F]` openapi L39–43 |
| 错误码 | `400` / `409` / `422` | `[F]` openapi L44–46 |
| 业务要点 | 服务端权威定价 + 价格快照；`PENDING_PAYMENT`；不扣库存 | `[F]` |
| 幂等 | `(CREATE, key)` 唯一；同 key 同规范化 payload → 重放；同 key 异 payload → 409 | `[F]` + `[D]` scope 命名 |

**错误细分（本工程决策，须写入契约）**

| 场景 | HTTP | code | 标注 |
|---|---|---|---|
| JSON  malformed / 缺字段 / `quantity` 越界 / `customerName` 过短 / 缺 `Idempotency-Key` / key 长度越界 | 400 | `VALIDATION_ERROR` | `[D]` |
| `itemId` 不存在 | 422 | `UNSUPPORTED_ITEM` | `[D]` |
| 商品存在但 `available=false` | 422 | `ITEM_UNAVAILABLE` | `[D]` |
| 同 key 异规范化 payload | 409 | `IDEMPOTENCY_KEY_REUSED` | `[F]` 码 + `[D]` 判定规则 |
| 建单期 advisory 库存不足 | 409 | `INSUFFICIENT_STOCK` | `[D]`（与支付期同码，语义一致） |
| 同一请求体内 `itemId` 重复 | 422 | `DUPLICATE_ORDER_LINE` | `[D]`（聚合为单行或拒绝，须在 ADR 定） |

> `[U]` 同一 `itemId` 重复出现是合并数量还是拒绝？材料未规定。暂定拒绝（`DUPLICATE_ORDER_LINE`），登记待确认。

### E3 · `GET /api/v1/orders/{orderId}`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | 无 | `[F]` |
| 路径参数 | `orderId`：UUID 字符串 | `[F]` openapi L132–138 |
| 成功 | `200` + `Order` | `[F]` |
| 错误 | `404` → `ORDER_NOT_FOUND` | `[F]` 码 `[D]` |
| 业务要点 | 返回当前实体与价格快照；`paidAt` 为 `null` 直到 PAID；**不得返回历史命令结果** | `[F]` + 专家约束 |
| 非法 UUID | 400 `VALIDATION_ERROR`；不存在但格式合法 → 404 | `[D]` |

### E4 · `POST /api/v1/orders/{orderId}/payments/mock`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | 无 | `[F]` |
| 请求头 | `Idempotency-Key` 必填（同 E2 约束） | `[F]` openapi L72 |
| 请求体 | `MockPaymentRequest.outcome` ∈ {`APPROVE`,`DECLINE`} | `[F]` openapi L263–267 |
| 成功 | `200` + `PaymentResult{outcome, order}`，`outcome` ∈ {`APPROVED`,`DECLINED`} | `[F]` |
| 错误 | `400` / `404` / `409` | `[F]` openapi L84–86 |
| APPROVE 效果 | 同事务：锁 → 复核 PENDING → 校验库存 → 扣减恰好一次 → `status=PAID` + `paidAt` + version++ → 落幂等记录 | `[F]` |
| DECLINE 效果 | 保持 PENDING_PAYMENT，**不扣库存、不生成小票** | `[F]` |
| 重试语义 | 已 PAID 后，无论同 key 还是**不同 key**，APPROVE/DECLINE 均无害：返回 `APPROVED` 与原 order，不二次扣库、不回退 | `[F]` assignment §3.6 + openapi description |
| 幂等冲突 | `(PAY, key)` 同 key 异 outcome → 409 `IDEMPOTENCY_KEY_REUSED`，原结果不变 | `[D]`（规范只明说创建冲突，支付侧为本工程对称决策） |

**错误细分**

| 场景 | HTTP | code | 标注 |
|---|---|---|---|
| 订单不存在 | 404 | `ORDER_NOT_FOUND` | `[F]`+`[D]` |
| outcome 非法 / 缺 key / key 越界 | 400 | `VALIDATION_ERROR` | `[D]` |
| 库存不足（APPROVE） | 409 | `INSUFFICIENT_STOCK`；订单仍 PENDING，库存不变 | `[F]` |
| 已 PAID 且同 key 不同 outcome | 409 | `IDEMPOTENCY_KEY_REUSED` | `[D]` |
| 已 PAID 且不同 key、任意 outcome | 200 | 重放 `APPROVED` 结果 | `[F]` |

### E5 · `GET /api/v1/orders/{orderId}/receipt`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | 无 | `[F]` |
| 成功 | `200` + `Receipt` | `[F]` |
| 错误 | `404` 订单不存在；`409` 未支付 → `ORDER_NOT_PAID`（fixtures 原文消息："Receipt is available only after confirmed payment."） | `[F]` |
| 业务要点 | 仅 PAID 可见；金额取订单快照；`paidAt` 必填 | `[F]` |
| 小票实体 | 派生视图，不单独建表（见 ADR-008） | `[D]` |

### E6 · `GET /api/v1/owner/orders`

| 项 | 内容 | 标注 |
|---|---|---|
| 认证 | HTTP Basic（`ownerBasic`），失败 `401` + `WWW-Authenticate` 挑战头 | `[F]` openapi L102–124, L169–177 |
| 查询参数 | `status` 可选，枚举仅 `PAID`，默认 `PAID` | `[F]` |
| 成功 | `200` + `PaidOrdersResponse{orders[]}` | `[F]` |
| 错误 | `401` → `UNAUTHORIZED` | `[D]` 码 |
| 排序 | `paidAt ASC`，tie-breaker `orderNumber ASC`（稳定、确定性） | `[F]` assignment §2 + `[D]` tie-breaker 取 orderNumber |
| 安全 | 密码哈希存储、常量时间比较、Authorization 头不得进入日志；Basic 仅 demo，须声明 TLS 前提 | `[F]` + `[D]` |
| 范围 | 只返回 PAID；`status` 传非 PAID 值 → 400 `VALIDATION_ERROR`（当前切片不支持） | `[D]` |

---

## 3. 稳定错误码注册表（契约的一部分）

| code | HTTP | 含义 | 可重试 | 副作用 | 来源 |
|---|---|---|---|---|---|
| `VALIDATION_ERROR` | 400 | 语法/结构/约束错误 | 否（改请求后） | 无 | `[D]` |
| `UNSUPPORTED_ITEM` | 422 | `itemId` 不在目录 | 否 | 无 | `[D]` |
| `ITEM_UNAVAILABLE` | 422 | 商品下架 | 否 | 无 | `[D]` |
| `DUPLICATE_ORDER_LINE` | 422 | 同一 `itemId` 重复 | 否 | 无 | `[D]`+`[U]` |
| `ORDER_NOT_FOUND` | 404 | 订单 id 不存在 | 否 | 无 | `[D]` |
| `UNAUTHORIZED` | 401 | Owner 认证失败 | 否 | 无 | `[D]` |
| `INSUFFICIENT_STOCK` | 409 | 库存不足（建单 advisory / 支付 authoritative） | 是（补货后） | **无**：不落单/不扣库/不转状态 | `[F]` fixtures |
| `IDEMPOTENCY_KEY_REUSED` | 409 | 同 key 异 payload/outcome | 否 | **无**：原记录不变 | `[F]` fixtures |
| `ORDER_NOT_PAID` | 409 | 未支付取小票 | 是（支付后） | 无 | `[F]` fixtures |
| `INTERNAL_ERROR` | 500 | 仅未预期异常兜底 | 视情况 | 事务须回滚 | `[D]` |

**错误响应统一形态**（`ApiError`）：`{code, message, details?}`；`code` 稳定、`message` 可人读、`details` 放字段级错误。业务失败**绝不**映射 500。

---

## 4. 契约偏离登记

| 项 | OpenAPI 基线 | 本工程 | 理由 |
|---|---|---|---|
| 错误码枚举 | 未枚举具体 code | 上表 10 个稳定 code | `[F]` fixtures 只给 3 个，其余为 `[D]`；属**扩展非不兼容** |
| 重复订单行 | 未约束 | 拒绝 422 | `[U]` 待确认 |
| 建单期库存校验 | 未明示 | advisory 409 | `[D]`，见 ADR-001 |
| 支付 key 冲突 | 未明示 | 409 对称处理 | `[D]` |
| 小票实体 | schema 独立 | 派生视图 | `[D]`，HTTP 形态不变，兼容 |

> 以上均为**响应体兼容**的扩展；不改动任何既有字段、状态码或路径。若后续决定改变，须同步更新本表、OpenAPI、源码、测试、变更记录与 manifest，旧版本不覆盖。
