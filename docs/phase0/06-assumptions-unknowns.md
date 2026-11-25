# 06 · 假设、UNKNOWN 与待确认项

> Phase 0 工件 · **禁止把 UNKNOWN 补成默认值后当成业务事实**
> 每项标注：`[F]` 原文有据 / `[D]` 本工程决策（有代价）/ `[S]` 建议扩展 / `[U]` 材料未规定
>
> 本文件的存在本身就是面试素材：能在 60 分钟讨论里主动说出"哪些是我假设的、为什么这样假设、代价是什么"，直接回应反馈中的"业务边界与取舍讨论不够深入"。

---

## 1. 必须显性化的 UNKNOWN 清单

| ID | 主题 | 材料实际说了什么 | 缺口 | 标注 | 本工程临时处理（仅为推进，非业务事实） | 影响面 | 需谁确认 |
|---|---|---|---|---|---|---|---|
| U-01 | 幂等键 TTL | 只说"同 key 不重复建单/冲突" | 未说保留多久 | `[U]` | 作业期内永久保留，不过期 | 存储增长；过期后重放风险 | 面试官/产品 |
| U-02 | payload 相同定义 | 只说"同 payload" | 未说字节级还是语义级 | `[U]` | 语义级 canonicalization（见 05） | 误判冲突 vs 误判相同 | 面试官 |
| U-03 | 幂等键是否跨端点唯一 | 未规定 | CREATE/PAY 是否共享命名空间 | `[U]` | `(scope,key)` 隔离 | 客户端复用追踪 ID 时是否误冲突 | 面试官 |
| U-04 | 重叠促销 | 规则 3 说"seed 无重叠"；"每单元最多折扣一次" | 多活动重叠如何分配未规定 | `[U]` | 配置期禁止重叠；运行时若发现重叠则拒绝启动/告警 | 定价确定性 | 产品 |
| U-05 | 同 `itemId` 重复行 | schema 未禁止 | 合并数量还是拒绝 | `[U]` | 拒绝 422 `DUPLICATE_ORDER_LINE` | API 兼容性 | 面试官 |
| U-06 | `orderNumber` 生成 | 示例 `C-1001` | 生成策略/起始值/并发安全未规定 | `[U]` | DB 序列从 1001 起；唯一约束兜底；**禁止 MAX+1** | 并发重复编号 | 面试官 |
| U-07 | `paidAt` 时间源 | 只说格式 date-time | 应用时钟 vs DB 时钟、时区未规定 | `[U]` | 单实例 + DB 事务内生成；统一 UTC（Instant） | 多实例时钟漂移/排序抖动 | 面试官 |
| U-08 | DECLINE 是否记录尝试 | 只说"允许后续再付" | 是否持久化失败尝试未规定 | `[U]` | 不建独立表；可在幂等记录中留痕 `[S]` | 审计深度 | 面试官 |
| U-09 | 建单期是否校验库存 | 规则 5 只约束 APPROVE | 建单期行为未明示 | `[U]` | 做 advisory 校验，不足 409；权威校验仍在 APPROVE | 用户体验 vs 库存新鲜度 | 面试官 |
| U-10 | owner 凭据来源 | "避免明文存储" | 配置注入 vs 数据库、初始账号怎么来 | `[U]` | demo 凭据经环境变量注入，DB 存 bcrypt 哈希 | 启动配置失败风险（回应反馈） | 面试官 |
| U-11 | 小票是否独立实体 | schema 有 `Receipt` | 是否需独立表/独立编号 | `[U]` | 派生视图，不建表 | 审计/重打印扩展 | 面试官 |
| U-12 | `available` 与 `availableStock` 关系 | 两者都在 MenuItem | 是否 `available = stock>0` | `[U]` | 两独立字段：`available` 人工上下架，`stock` 实时数量 | 下架但有库存时的行为 | 产品 |
| U-13 | `status` 查询参数非 PAID 值 | enum 仅 PAID | 传其他值是 400 还是忽略 | `[U]` | 400 `VALIDATION_ERROR` | 客户端兼容 | 面试官 |
| U-14 | 支付响应中的 `outcome` 在已 PAID 重试时 | 规范说"无害" | 返回 APPROVED 还是 DECLINED | `[U]` | 返回 APPROVED（实体为 PAID） | 客户端状态机一致性 | 面试官 |

---

## 2. 已从原文锁定的事实（不需要假设）

| ID | 事实 | 来源 |
|---|---|---|
| F-01 | 三种商品与价格/库存：Cappuccino 450/10、Croissant 350/8、Cookie 250/12 | fixtures + 共享规范 §5 |
| F-02 | 1+1：Cappuccino+Croissant，bundle 700，`min(qtyA,qtyB)` | 共享规范规则 3 + fixtures |
| F-03 | 样例：2C+1Cr → 1250 − 100 = 1150 | fixtures |
| F-04 | 支付两态 PENDING_PAYMENT / PAID | OpenAPI `Order.status` enum |
| F-05 | APPROVE 原子：校验库存 + 恰好扣一次 + 转 PAID | 共享规范规则 5 |
| F-06 | DECLINE 非破坏性，允许后续尝试 | 共享规范规则 4 |
| F-07 | 同 key 同 payload 不重复建单/扣库；异 payload 冲突 | 共享规范规则 6 |
| F-08 | 已 PAID 后不同 key 重试无害 | assignment §3.6 |
| F-09 | 小票仅 PAID；队列 `paidAt ASC` + 稳定 tie-breaker | 共享规范规则 7 |
| F-10 | Owner 端点需认证；密码不明文；不记录凭据 | 共享规范规则 8 + assignment §3.8 |
| F-11 | 错误码 `INSUFFICIENT_STOCK` / `ORDER_NOT_PAID` / `IDEMPOTENCY_KEY_REUSED` 及原文消息 | fixtures `errors` |
| F-12 | 技术栈 Java/Spring Boot 或 Kotlin/http4k；模块化单体；API-first | assignment §1/§4 |
| F-13 | 60 分钟讨论会问状态机、隔离、竞态、幂等、错误映射、模块边界、测试、异步回调 | assignment §7 |

---

## 3. 本工程主动做出的决策（有代价，可追溯 ADR）

| ID | 决策 | 代价 | ADR |
|---|---|---|---|
| D-01 | 库存只在 APPROVE 锁内扣，建单只 advisory 检查 | 用户到支付时才知道缺货；真实异步支付下存在"钱已收但库存不足"窗口 | ADR-001 |
| D-02 | 悲观行锁 + 条件更新 + DB CHECK，不先上乐观锁 | 高并发吞吐下降；须固定加锁顺序防死锁 | ADR-002 |
| D-03 | 幂等双 scope + 状态守卫两层 | 多一张系统表；需维护 canonicalization 算法 | ADR-003 |
| D-04 | 价格快照落在 order_line，不 join 目录 | 目录改价后历史订单价格不一致（视为特性，利于审计） | ADR-004 |
| D-05 | 模块化单体、单库单事务 | 部署耦合；须靠纪律防止跨模块改表 | ADR-005 |
| D-06 | 同步 mock 支付，预留异步回调迁移路径 | 不覆盖真实 provider 的乱序/至少一次投递 | ADR-006 |
| D-07 | UUID 主键 + DB 序列 orderNumber | 序列依赖具体数据库；需唯一约束兜底 | ADR-007 |

---

## 4. 明确排除（不是 UNKNOWN，是范围决定）

来自共享规范 Scope decision 与 assignment §5：BOM、预留库存、退款、小费、税务、多门店、财政合规、真实支付网关、事件总线/微服务、客户/owner UI、目录 CRUD、活动管理 UI、日报。**这些不是遗漏，写进 README 的 Limitations。**

---

## 5. 面试前置动作

1. 把 U-01..U-14 中**最可能被追问的 5 个**（U-01 TTL、U-03 跨 scope、U-04 重叠促销、U-06 编号、U-07 时间源）准备成"先说假设 → 说理由 → 说代价 → 说怎么验证"的四段式回答。
2. 演示时主动展示 `06-assumptions-unknowns.md`，说明"我没有把这些猜成业务事实"。
3. 若面试官给出明确答案，**回写本文件并把 `[U]` 升级为 `[F]`**，同时同步契约、源码、测试、README、manifest；旧版本不覆盖。
