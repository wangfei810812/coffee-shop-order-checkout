# ADR-005 · 模块化单体边界

## 状态
`Accepted`

## 背景
- assignment §1：modular monolith；§2：模块分离会被 live discussion 追问。
- 共享规范 §4：后端一个模块化单体 HTTP API，API-first。

## 决策
按以下模块划界，依赖单向，跨模块走接口/端口，禁止跨模块直接改表：

| 模块 |  owning 表 | 职责 | 依赖 |
|---|---|---|---|
| `menu` | category, menu_item, combo_offer | 目录读模型、库存、活动、定价所需数据 | 无 |
| `ordering` | orders, order_line | 订单聚合根、价格快照、建单、幂等 CREATE | → menu（只读） |
| `payment` | （PAY 幂等记录在共享系统表） | mock 支付、状态转移、扣库编排 | → ordering（领域接口）、menu（库存） |
| `owner` | owner_account | 认证、已付队列读模型 | → ordering（只读） |
| `shared` | idempotency_record | Money、ApiError、Idempotency、correlation id | 被以上依赖 |

**事务边界**：APPROVE 事务跨越 `payment`/`ordering`/`menu` 三模块但同库同事务；这是模块化单体相对微服务的直接收益，须在设计说明中明确"这是有意选择，不是边界泄漏"。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| 按技术分层（controller/service/repo 全局） | 直观 | 业务边界模糊，而"职责边界解释模糊"正是常见失分点 | 不利于答辩 |
| 微服务拆分 | 独立部署、独立扩容 | 单事务丢失、需 saga/outbox、5–8h 不可控 | 超出范围与预算 |
| **模块化单体 + 端口** | 单事务、可讲解、可演进 | 部署耦合、靠纪律防跨模块改表 | **选用** |

## 代价与后果
- 正面：一次提交保证原子扣库；目录/活动/支付/owner 边界清晰，能逐层讲职责。
- 负面：所有模块同进程同库；需靠代码评审与包可见性约束防止越界。
- 明确不做：事件总线、服务发现、跨服务事务。

## 验证方式
- 代码审阅：依赖方向无环；`owner` 不出现写订单路径；customer 端点不暴露 owner 凭据。
- O08：owner 401 + 稳定排序；客户端点无认证即可用。
- 设计说明中给出模块图，讨论时作为讲述锚点。

## 同步点
`02-data-model-er.md` 表清单、`04-invariants.md` A-6、`07-expected-results.md` O08。
