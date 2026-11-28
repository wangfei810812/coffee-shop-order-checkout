# Coffee Shop 高级后端任务：需求解读与实现规划

> 范围说明：本文只做需求解读、边界分析与实现步骤规划，**不含任何代码实现**。
> 依据文件：`docs/reqs/01_Shared_Coffee_Shop_Specification_v1_1.docx`、`docs/reqs/04_Backend_Engineer_Senior_Assignment.docx`、`docs/reqs/openapi-draft.yaml`、`docs/reqs/reference_fixtures.json`（均为原文提取，权威层级：共享规范 > 角色任务书 > OpenAPI > fixtures 示例）。

---

## 一、任务全景解读

### 1.1 这是一个什么性质的任务
- **形式**：5–8 小时离线作业 + 60 分钟结构化在线讨论（Senior Backend 轨道）。
- **范围刻意收窄**：只实现「Order and Checkout」垂直切片，不是完整咖啡店产品。原文强调 *Prioritize correctness, persistence, API compatibility, tests and reproducible startup*。
- **技术栈**：Java/Spring Boot 或 Kotlin/http4k；模块化单体（modular monolith）；API-first（OpenAPI 契约先行）。
- **重点不在功能数量，而在正确性、边界与可复现性能否被清晰说明**——这正是任务书 "Prioritize correctness, persistence, API compatibility, tests and reproducible startup" 的直接含义。

### 1.2 必须交付的六条 API
| 端点 | 核心职责 | 关键约束 |
|---|---|---|
| `GET /api/v1/menu` | 类目、可售商品、价格（minor units）、库存、生效中的 1+1 活动 | 价格来自服务端配置，非客户端 |
| `POST /api/v1/orders` | 接收姓名+数量行，服务端权威定价，建 PENDING_PAYMENT | 必须支持 Idempotency-Key；价格快照 |
| `GET /api/v1/orders/{id}` | 状态、价格明细、已付时间 | 不泄露历史命令结果；404 映射 |
| `POST /api/v1/orders/{id}/payments/mock` | APPROVE/DECLINE 确定性结果 | APPROVE 原子查库+扣库+转 PAID；幂等；不同 key 重试也无害 |
| `GET /api/v1/orders/{id}/receipt` | 小票 | 仅 PAID 可见，否则 409 `ORDER_NOT_PAID` |
| `GET /api/v1/owner/orders` | 已付订单队列 | Basic 认证；按 `paidAt` 升序 + 稳定 tie-breaker；401 带挑战头 |

### 1.3 规范中的「硬规则」（Normative，不可自由发挥）
1. 金额 = 非负整数 minor units，**禁止浮点**；单一币种。
2. 订单含姓名 + 至少一条 item/quantity；**创建时**生成服务端价格快照（subtotal / discount / total）。
3. 1+1：`eligible = min(qtyA, qtyB)`，每个商品单元最多被折扣一次；种子数据无重叠活动。
4. DECLINE 后保持 PENDING_PAYMENT，允许后续再付；**不扣库存**。
5. APPROVE 是**原子**动作：校验库存 → 恰好扣减一次 → 标记 PAID；库存不足必须阻止转移。
6. 创建幂等（同 key 同 payload 不重复建单；同 key 异 payload 冲突）；支付重试不产生重复库存变动。
7. 小票仅 PAID；队列排序 `paidAt ASC` + 稳定 tie-breaker。
8. Owner 端点需认证；密码不明文；不记录凭据。

### 1.4 业务数据锚点
- 商品：Cappuccino 450/库存10、Croissant 350/库存8、Cookie 250/库存12（USD minor units）。
- 活动：Cappuccino + Croissant，bundle 700 → 每对省 100。
- 样例购物车：2×Cappuccino + 1×Croissant → subtotal 1250，discount 100，total 1150。
- 稳定错误码示例：`INSUFFICIENT_STOCK`、`ORDER_NOT_PAID`、`IDEMPOTENCY_KEY_REUSED`。

### 1.5 交付物清单（别漏）
源码、OpenAPI 契约、schema/migrations、测试、简短设计说明、README、`docker compose up --build`（或单命令替代）、六个端点的示例 HTTP 请求、demo 凭据（仅本地）、事务边界/价格快照/持久化/幂等键生命周期的设计说明、第三方与 AI 辅助声明、假设与限制。

---

## 二、需求逐条拆解：要做的具体事情

### 2.1 数据模型推导（≤5 业务表 + 系统表）
- `menu_item(id, category_id, name, price_minor, currency, available_stock, available)`
- `combo_offer(id, name, first_item_id, second_item_id, bundle_price_minor, active)`
- `orders(id UUID PK, order_number UNIQUE, customer_name, status, currency, subtotal_minor, discount_minor, total_minor, version, created_at, paid_at)`
- `order_line(id, order_id FK, item_id, name_snapshot, unit_price_minor, quantity, line_total_minor)` —— **快照字段，不 join 目录重算**
- `idempotency_record(key, scope, payload_hash, response_snapshot, status, created_at, UNIQUE(scope,key))` —— 系统表
- `owner_account(id, username, password_hash, ...)` —— 系统表（若用配置注入亦可，但要说明）
- 建议约束：`CHECK (available_stock >= 0)`、`CHECK (paid_at IS NULL OR status='PAID')`、唯一约束兜底并发。

### 2.2 状态机（单调，不可逆）
```
PENDING_PAYMENT ──APPROVE(库存足)──> PAID
PENDING_PAYMENT ──DECLINE──────────> PENDING_PAYMENT
PAID ──APPROVE(不同 key 重试)──────> PAID（no-op，返回原结果，不扣库）
PAID ──DECLINE(迟到回调)───────────> PAID（不得回退）
```
关键点：**PAID 是终态**。已 PAID 后再收到 DECLINE 属迟到回调，按单调状态机安全忽略或重放，不回退。

### 2.3 事务边界（本任务的心脏）
APPROVE 必须在**一个事务内**完成四件事：
1. 按确定顺序锁 order 行与 inventory 行（`SELECT ... FOR UPDATE`，固定加锁顺序防死锁）；
2. 复核 `status == PENDING_PAYMENT` 且库存充足；
3. 扣库存 + 写 `paid_at` + 状态转 PAID + version++；
4. 落幂等记录 / 事件。
任何一步失败 → 整笔回滚，不留半条库存变动、不留成功命令记录。

### 2.4 定价引擎（纯函数，最容易写出高质量单测）
- `subtotal = Σ(unit_price × qty)`
- `discount = Σ over offers [ min(qtyA,qtyB) × (priceA + priceB − bundlePrice) ]`
- 边界：数量为 0 → 0 对；bundle 价格 > 单买之和 → 配置应拒绝或折扣 clamp；**重叠活动**需确定性分配（按节省额降序消耗单元）或配置期禁止重叠。
- 全整数运算，long/int64 防溢出。

### 2.5 幂等的双命名空间（最容易含混的地方）
- **创建幂等**：`scope=CREATE` + key + 规范化 payload 哈希。同 key 同 payload → 重放 201 与原 JSON；同 key 异 payload → 409 `IDEMPOTENCY_KEY_REUSED`，原订单不变。payload 必须先做 **canonicalization**（字段排序、空白归一），否则语义相同但字节不同的 JSON 会误判冲突。
- **支付幂等**：`scope=PAY` + key 做结果重放；但**真正的防护是订单状态**——「不同 key 重试也不重复扣库」要求有第二层状态守卫（`if status==PAID → no-op`）。
- 明确：key 不是全局唯一，而是 `(scope, key)` 唯一；要能解释为什么（否则创建 key 会误伤支付）。

### 2.6 安全与运维
- Owner Basic 仅 demo，必须声明 TLS 前提；密码用 bcrypt/argon2/PBKDF2 哈希 + 常量时间比较；禁止把 Authorization 头写进日志；配置走环境变量，启动期 fail-fast 校验。
- Docker compose 固定版本、seed 幂等（`INSERT ... ON CONFLICT DO NOTHING` 或 Flyway 迁移）、healthcheck、不依赖联网拉取。

---

## 三、八条最小验证用例（逐条对应「证明什么」）
| 用例 | 证明的不变量 | 常见错误实现 |
|---|---|---|
| 定价 2C+1Cr = 1150 | 整数定价 + min() 逻辑 | 用 double 算钱；discount 算成 200 |
| 非法数量/商品 → 4xx + 稳定码，无落单 | 校验前置、错误码稳定、不产生副作用 | 返回 500；校验发生在事务中但没回滚 |
| 同 key 同 payload 重放 | 创建幂等 + 原响应一致 | 第二次返回不同 orderNumber/时间 |
| 同 key 异 payload → 409，原单不变 | payload 哈希 + 冲突不覆盖 | 只比 key 不比 payload，或反之 |
| DECLINE 后 pending、库存不变、小票 409 | 非破坏性失败 | 失败路径也扣了库存 |
| 成功支付 + 重试 | 单次状态转移 + 单次扣库 | 用不同 key 重试导致二次扣库 |
| 抢最后一件的竞态 | 事务/锁正确性、无负库存 | 测试用 `Thread.sleep` 不可靠；无 DB CHECK 兜底 |
| Owner 队列：401 + 确定性排序 | 认证边界 + `paidAt`+tie-breaker | 只按 paidAt 排序，同秒顺序抖动 |

---

## 四、边界问题与决策依据

### 4.1 支付状态机
- **状态与转移权**：两态单调转移，只有 APPROVE / DECLINE 能触发；PAID 是终态，迟到的 DECLINE 或 APPROVE 按 no-op 处理，不回退。
- **非法转移**：映射 409 而非 500。
- **响应丢失（客户端 UNKNOWN）**：不换新 key 自动重做；同 key 幂等重放取回原结果；跨 key 由状态守卫兜底。

### 4.2 数据库隔离与事务边界
- **隔离级别与锁的分工**：READ_COMMITTED + `SELECT ... FOR UPDATE` 足够——隔离级别解决读现象，行锁解决写竞争。
- **`@Transactional` 的坑**：默认只回滚 RuntimeException；自调用不经代理会失效；checked exception 不回滚。
- **乐观锁备选**：需处理 version 冲突重试与饿死风险。
- **事务内的远程调用**：本切片把 mock 支付做成同库同事务；真实网关必须移出事务，落到 outbox / saga。

### 4.3 竞态与超卖（最重要的边界）
- **两个 APPROVE 争最后一件**：原子条件更新 `UPDATE ... WHERE stock >= qty` + 受影响行数判定；`CHECK (stock >= 0)` 作最后防线；固定加锁顺序防死锁；orderNumber 与 key 由唯一约束兜底。
- **为什么创建期不扣库**：DECLINE 必须非破坏性；创建期检查只是 UX 快速失败，权威检查必须在 APPROVE 的锁内完成——两次检查职责不同，这是关键区分。

### 4.4 幂等键生命周期
- **存储与比对**：`(scope, key)` 唯一索引 + payload 规范化哈希 + 原子插入；响应快照一起存以便原样重放。
- **TTL**：需明确过期策略，以及「TTL 过期后旧请求重放」的风险。
- **并发同 key**：一个成功、一个冲突，靠 DB 唯一约束而非应用层 check-then-act。
- **跨端点**：key 不是全局唯一，`(scope, key)` 才唯一，否则创建 key 会误伤支付。

### 4.5 错误映射（400 / 409 / 422 / 404 的边界）
- **边界**：400=语法/结构错（缺 key、坏 UUID、quantity 越界）；422=语义错（未知 itemId、商品不可售）；409=状态冲突（库存不足、幂等冲突、未支付取小票）；404=订单不存在；401=owner 未认证且带 `WWW-Authenticate`。
- **未知 itemId 用 422 而非 404**：URL 指向的集合资源存在，问题在请求体的语义内容。
- 错误码稳定、可机读、写进契约；业务失败绝不 500。

### 4.6 模块边界（modular monolith）
- **划分**：menu（目录/活动/库存读）、ordering（订单聚合、定价快照、状态机）、payment（mock 网关与转移）、owner/identity（认证、已付队列）、shared（Money、Error、Idempotency）。依赖单向，通过端口/接口通信，禁止跨模块直接改表。
- **为什么不拆微服务**：单库单事务是原子扣库的最简单保证；代价是部署耦合与纪律成本。将来若拆，路径是 saga + outbox + 最终一致 + 补偿。

### 4.7 测试有效性
- **分层**：定价与状态机用纯单测；仓储用真 DB（H2/Postgres + Testcontainers）；竞态用 CyclicBarrier/CountDownLatch 同步两个线程，不用 sleep；断言业务可观察结果（一次 PAID、库存恰好减 1、无负数），不断言实现细节；契约测试校验响应符合 OpenAPI。
- **有效性自检**：哪个用例能抓住「重复扣库」？去掉 DB CHECK 后哪个用例会失败？——答不出来即说明没测到不变量。

### 4.8 从 mock 支付到异步 provider 回调（assignment §7 明确要求讨论）
- **迁移路径**：新增 PAYMENT_INITIATED / EXPIRED 等状态；webhook 按 provider event id 幂等（唯一约束）、签名校验、乱序与至少一次投递、对账与超时。
- **关键 tradeoff**：钱已在网关捕获但本地库存不足 → 要么下单前预占库存（reservation + 过期释放），要么支付后补偿退款。**这正是「创建期不扣库」决策在真实世界付出的代价。**

### 4.9 价格快照与目录变更
- **快照位置**：落在 order_line 与订单汇总；GET 与小票都读快照；目录改价不影响历史订单。
- **代价**：历史价格可能与当前目录不一致——这是特性不是 bug，利于审计与纠纷处理。

### 4.10 可观测性与 Tracking ID
- **贯穿链路**：请求级 correlation id 贯穿 MDC、日志、错误响应、幂等记录；区分 request id / idempotency key / order id / payment attempt id 四种标识；日志不记录凭据。

---

## 五、交付要求 → 设计关注点 → 本仓库的体现

| 交付要求 | 设计关注点 | 体现方式 |
|---|---|---|
| 一条命令能起来，缺配置时给出明确错误 | 可复现交付 | `docker compose up --build` + healthcheck；启动期配置校验 fail-fast，缺配置给明确错误而非 NPE；seed 幂等；`scripts/smoke.sh` 跑通六端点并断言状态码；固定依赖版本，避免运行时联网拉取 |
| 请求级 correlation id 贯穿全链路 | 可观测性 | `X-Request-Id` → filter → MDC → 日志 → 错误响应 → 幂等记录 → demo 活动面板；精确区分 request id / idempotency key / order id / payment attempt id 四种标识 |
| 概念精确、职责边界清楚 | 概念精确与职责边界 | 术语边界：事务原子性/隔离性、ACID vs CAP、幂等 vs exactly-once、乐观/悲观锁、401 vs 403、409 vs 422、`@Transactional` 传播与回滚；每层职责一句话：Controller=HTTP 转换与形状校验，Application=事务边界与编排，Domain=规则与状态机，Repository=仅持久化；每个决策用「背景→选项→选择→代价→验证」五段式表达 |
| 结论先行、结构化表达 | 结构化表达 | 先画状态机与模块图再展开细节，用图承载复杂度；表达用 PREP（Point-Reason-Example-Point）或 SCQA；歧义先界定范围（A 还是 B），不发散 |

**归纳：交付可靠性 → 代码所有权 → 工程化意识 → 概念精确与边界清晰 → 显式权衡 → 结构化表达，这条链是本次任务的评价主线。** 前两项由流程保证，中间两项由设计文档与术语约定保证，最后一项由表达保证。

---

## 六、让上述要求可见的工件

以下工件各自对应一项交付要求：
1. **README 顶部放「一键启动 + Smoke 命令 + 演示脚本」** → 消除启动失败风险。
2. **`design-note.md` 用 ADR 表格**记录六个决策：价格快照、扣库时机、锁策略、幂等作用域、单体边界、mock→回调迁移路径。每行含「选择/理由/代价/验证」→ 让每项取舍有据可查。
3. **请求链路图 + 状态机图**（哪怕手画进 README）→ 让结构一眼可见，也为文档提供叙述锚点。
4. **日志示例片段**展示 correlation id 串起 create/pay → 体现 correlation id 的端到端贯穿。
5. **错误码表**写进 OpenAPI 与 README → 体现 API-first 与边界清晰。
6. **测试命名即规格**：如 `approve_with_last_item_concurrently_deducts_exactly_once` → 不变量在测试名里直接可见。
7. ** Limitations 段**主动写清楚：Basic 仅 demo、无真实支付、无并发压测、库存无预占 → 诚实标注 UNKNOWN，比扩大声明更可信。

---

## 七、实现步骤（规划，不实现）

**Phase 0 — 契约与期望结果先锁（先于任何代码）**
- 读透 4 份材料；产出：端点×状态码×错误码表、ER 图、状态机、不变量清单、payload canonicalization 规则、ADR 模板。
- 明确所有 UNKNOWN（如 TTL、重叠促销、跨 scope key）并写成假设，不擅自补默认值。

**Phase 1 — 可复现骨架**
- Spring Boot 模块化多模块（或包级模块）+ OpenAPI 契约入库；Docker compose + healthcheck + 幂等 seed；启动期配置校验；`/actuator/health`。
- 立刻跑 smoke 脚本验证空壳六端点可达 → 先解决「启动失败」风险。

**Phase 2 — 领域层（纯逻辑，无框架依赖）**
- Money/minor units、定价引擎、状态机守卫、校验规则、payload 规范化哈希；配套纯单测（含 2C+1Cr=1150 与重叠活动边界）。

**Phase 3 — 持久化层**
- Schema + 约束 + 迁移；仓储接口；APPROVE 的事务脚本；行锁/条件更新；并发测试（barrier 同步，无 sleep）；独立闭库重开核对库存与订单。

**Phase 4 — API 层**
- Controller 只做转换；全局异常→稳定错误码映射；幂等 filter/interceptor；Owner Basic 认证 + 常量时间比较 + 日志脱敏；correlation id 贯穿。

**Phase 5 — 端到端与契约验证**
- 真实 HTTP 请求跑 8 条验收用例；响应对 OpenAPI schema 校验；demo 脚本固化示例请求与断言。

**Phase 6 — 文档与演示**
- README、design-note（ADR）、示例请求、限制声明、AI 辅助声明；演示脚本完整跑通 ≥1 次；逐条核对第四节的边界问题。

**Phase 7 — 术语与取舍备忘**
- 术语表（含英文对照）、五段式取舍清单、状态机与模块图各一张；陈述顺序统一为「结论 → 约束 → 备选 → 理由 → 代价 → 验证」。

---

## 八、技术选型倾向与代价
- **Java/Spring Boot**（生态成熟，事务与 `@Transactional` 语义清晰、易解释）vs **Kotlin/http4k**（简洁、冷启动快）——选熟悉的一个，理由落在「限定时间内把正确性做扎实」。
- **H2（Postgres 模式）或 Postgres + Testcontainers**：前者零依赖易 demo，后者更贴近生产；代价是 demo 依赖 Docker。
- **悲观锁 `FOR UPDATE` + 条件更新 + DB CHECK**：本 case 并发量小，正确性优先，牺牲高并发送吐。
- **创建期库存检查 = 快速失败（advisory）；APPROVE 锁内检查 = 权威（authoritative）**——两者职责不同，不可互相替代。
- **价格快照 vs 实时定价**：选快照，代价是目录改价后历史订单价格不一致（可接受且利于审计）。

---

## 九、常见实现陷阱（自查清单）
浮点算钱 · `paidAt` 在事务外生成导致时钟不一致 · 同秒 paidAt 无 tie-breaker · orderNumber 用 `MAX+1` 并发重复 · DECLINE 回退 PAID 状态 · 未规范化 payload 导致误判冲突 · 幂等 key 全局唯一误伤跨端点 · 日志打印 Authorization/凭据 · seed 重复执行报错 · Docker 运行时联网拉依赖 · checked exception 不回滚 · 竞态测试靠 sleep · 把业务冲突返回 500。

---

## 十、取舍陈述模板（五段式）
> **结论**：选 X。**约束**：A、B。**备选**：X / Y / Z。**理由**：…… **代价**：…… **控制代价的措施**：…… **验证方式**：……（对应哪条用例）。

示例（扣库时机）：
> 结论：库存只在 APPROVE 扣。约束：DECLINE 必须非破坏性、APPROVE 原子。选项：(1) 建单预占；(2) 支付时扣。选 (2) 因为预占需要过期释放机制，在 5–8 小时切片里会引入新状态与不一致风险；代价是用户到支付时才知道缺货，且真实异步支付下存在"钱已收但库存不足"的窗口；控制方式是创建期做 advisory 检查提升体验、APPROVE 锁内做 authoritative 检查保证正确、DB CHECK 兜底；验证是竞态测试与 declined 用例。这就是从 mock 迁移到真实回调时必须引入预占或对账的地方。

---

*实施顺序建议：先完成 Phase 0/1 的无代码工件并验证启动，再进入实现；术语与取舍备忘（第六、十节）与技术实现同步推进。*
