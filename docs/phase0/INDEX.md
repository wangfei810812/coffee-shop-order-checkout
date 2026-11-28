# Phase 0 · 契约与期望结果（已完成）

> 目标：在写任何代码之前，把业务规则、接口、数据模型、状态、幂等、不变量、UNKNOWN 和期望结果全部锁死。
> 产物是一组**语言无关**规格工件，可在 Java/Spring Boot 或 Kotlin/http4k 任一实现路径下复用。
> 状态：**DONE**。本阶段未编写实现代码，符合"先锁契约与期望结果"的要求。

---

## 1. 文件清单与建议阅读顺序

| 顺序 | 文件 | 内容 | 关注点 |
|---|---|---|---|
| 0 | `00-task-analysis.md` | 任务解读、边界分析与实现规划 | 全局背景 |
| 1 | `01-contract-matrix.md` | 六端点 × 状态码 × 错误码、10 个稳定错误码、契约偏离登记 | API 兼容性与错误映射 |
| 2 | `02-data-model-er.md` | Mermaid ER、5 业务表 + 2 系统表、字段/约束/索引 | 数据建模与持久化 |
| 3 | `03-state-machine.md` | 状态图、7 条转移、禁止转移、UNKNOWN_CLIENT_RECEIPT | 支付状态机（核心） |
| 4 | `04-invariants.md` | 36 条不变量 + 强制点 + 用例覆盖矩阵 | 业务边界与正确性 |
| 5 | `05-idempotency-canonicalization.md` | 语义级规范化、双 scope、响应重放、生命周期 | 幂等（核心） |
| 6 | `06-assumptions-unknowns.md` | 14 个 UNKNOWN、12 条已锁事实、7 项工程决策 | 取舍深度与 UNKNOWN 管理 |
| 7 | `adr/` | ADR-000 模板 + ADR-001..008 关键决策 | 设计取舍（tradeoff） |
| 8 | `07-expected-results.md` | 11 条精确期望结果 + 必测映射 + NOT_RUN 清单 | 测试有效性 |

---

## 2. 四层标注约定（全文通用）

| 标注 | 含义 | 处理方式 |
|---|---|---|
| `[F]` | 原文事实，可定位来源 | 不得更改；冲突时高层级文件胜出 |
| `[D]` | 本工程决策，有代价 | 必须有 ADR；可被 Superseded 但要留历史 |
| `[S]` | 建议/可选扩展 | 不占用必测时间；写进 Limitations |
| `[U]` | UNKNOWN，材料未规定 | **不补默认值当事实**；登记在 06，需评审/产品确认 |

---

## 3. Phase 0 锁定的关键结论（一页速记）

1. **权威层级**：共享规范 > 角色任务书 > OpenAPI > fixtures。fixtures 是示例，不证明唯一性/必填。
2. **状态机只有两态**，`PAID` 是吸收态，没有回退边；已付后任何 key 的任何 outcome 都返回 `APPROVED` no-op。
3. **库存只在 APPROVE 的锁内权威扣减**；建单期的检查是 advisory（409），不写库存。两层检查职责不同。
4. **一层事务**：锁 order → 锁 inventory（按 id 序）→ 条件更新扣库（受影响行数=1）→ 转 PAID + `paid_at` + version++ → 落幂等记录。`CHECK(stock>=0)` 是最后防线。
5. **幂等按 `(scope,key)`**，`CREATE` 与 `PAY` 隔离；payload 语义级规范化后取 SHA-256；存整份响应字节用于原样重放；同 key 异 hash → 409 不覆盖。支付侧还需**状态守卫**应对换 key 重试。
6. **价格快照**落 order_line 与 orders 汇总，读取侧不 join 现价；改价不影响历史订单是特性不是 bug。
7. **金额全整数 minor units**，`2×450 + 1×350 − min(2,1)×100 = 1150`。
8. **Owner** 用 Basic demo + 哈希口令 + 常量时间比较 + 日志脱敏；队列 `paidAt ASC, orderNumber ASC`。
9. **错误码 10 个**稳定注册；业务失败绝不 500；4xx 必须零副作用。
10. **11 条期望结果**覆盖 assignment 八条必测 + 未付小票 + 支付 key 冲突 + 建单期缺货；异步 provider 等标 `NOT_RUN`/`UNKNOWN`。

---

## 4. 交付要求与 Phase 0 工件的对应关系

| 交付要求 | Phase 0 的对应工件 |
|---|---|
| 一条命令能启动，缺配置时给出明确错误 | ADR-007 明确启动期 fail-fast 校验 + demo 凭据环境变量；07-expected-results O08 含认证用例；Phase 1 产出 smoke 脚本 |
| 请求级 correlation id 贯穿日志 | 05 §5 定义 `request_id` 与 `idem_key` 职责区分；02 在幂等记录落 `request_id`；ADR-007 日志贯穿 |
| 概念精确、职责边界清楚、取舍有据 | 04 不变量逐条写强制点；ADR-001..007 每篇含备选方案与代价；06 显式区分事实/决策/UNKNOWN |
| 结构化表达 | 01/03/04 提供结构化表格与状态图；ADR 模板强制"背景→选项→选择→代价→验证"五段式，可作为取舍陈述的结构骨架 |

---

## 5. Phase 0 完成定义（DoD）

- [x] 四份材料全部提取并标注来源（含 docx 正文、页眉页脚、无隐藏批注/脚注）。
- [x] 六端点契约矩阵与错误码注册表锁定，含契约偏离登记。
- [x] 数据模型 ER + 字段约束 + 索引意图，符合 5+2 表预算。
- [x] 状态机与 7 条转移、禁止转移清单、UNKNOWN_CLIENT_RECEIPT 规则锁定。
- [x] 不变量清单（36 条）与幂等/canonicalization 规则锁定。
- [x] 14 个 UNKNOWN 显性化，未被悄悄补成业务事实。
- [x] ADR-000 模板 + 8 条关键决策记录完成。
- [x] 11 条独立期望结果含 HTTP 期望、DB 断言、反向断言与 NOT_RUN 清单。
- [x] 未编写任何实现代码。

---

## 6. 给 Phase 1 的接口（下一步，需用户确认后执行）

Phase 1 将做"可复现骨架"：选技术栈与数据库 → 模块化工程骨架 → Docker compose + healthcheck + 幂等 seed → 启动期配置校验 → 空壳六端点可达 → smoke 脚本。

**Phase 1 开始前需要用户拍板两件事**（因为规格工件刻意保持语言无关）：
1. **技术栈**：Java/Spring Boot 还是 Kotlin/http4k？
2. **数据库**：H2（Postgres 模式，零依赖易 demo）还是 Postgres + Testcontainers（更贴近生产）？

> 在拍板前不会开始写代码。若用户希望我先给这两项的建议与代价对比，可在 Phase 1 前补一份选型说明（不写代码）。

**变更规则**：任何来自评审的新答案须回写 `06-assumptions-unknowns.md`，把 `[U]` 升级为 `[F]`，并同步 `01`/`02`/`03`/`04`/`05`/ADR/期望结果/后续 OpenAPI、源码、测试、README、变更记录与 manifest；**旧版本不覆盖**。
