# ADR-007 · 标识生成、时间源与凭据安全

## 状态
`Accepted`

## 背景
- fixtures 示例 `orderNumber: C-1001`、`createdAt`/`paidAt` 为 UTC `date-time`。
- assignment §3.8：避免明文密码与凭据日志；共享规范规则 8 同。
- UNKNOWN：U-06（编号生成）、U-07（时间源）、U-10（凭据来源）。

## 决策
1. `orders.id`：UUID（OpenAPI `format: uuid`），应用生成。
2. `orderNumber`：数据库序列从 1001 起，格式 `C-%d`；**禁止** `SELECT MAX+1`（并发重复）。唯一约束兜底。
3. `paidAt`/`createdAt`：统一 UTC `Instant`；`paidAt` 在 APPROVE 事务内生成，与状态转移同一时刻可追溯。单进程假设下不引入分布式时钟。
4. Owner 凭据：demo 用户名/密码哈希经环境变量注入（启动期 fail-fast 校验），DB 只存 bcrypt/argon2 哈希；认证用常量时间比较；HTTP Basic 仅本地 demo，README 声明 TLS 前提。
5. 日志：请求级 `request_id`（correlation id）贯穿日志、错误响应与幂等记录；Authorization 头/密码/支付数据**不进日志**。

## 备选方案
| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| `MAX+1` 生成 orderNumber | 无序列依赖 | 并发重复、竞态 | 明确禁止 |
| 应用时钟生成 paidAt | 简单 | 多实例漂移、时序不可靠 | DB/单源更稳 |
| 明文或 MD5 密码 | 实现快 | 违反规范、不可接受 | 直接排除 |

## 代价与后果
- 正面：编号并发安全；时间统一；敏感信息不落盘/不落日志，回应安全规则。
- 负面：依赖数据库序列能力（Phase 1 选库时确认）；demo 凭据需环境变量，演示前须配置——**这正是反馈中"缺配置启动失败"的直接对策点，必须写进 README 并做启动期校验**。
- 明确不做：OAuth/JWT/多租户、真实支付密钥、密钥轮换。

## 验证方式
- O08：无凭据 401 + `WWW-Authenticate`；正确凭据 200；DB 无明文密码；日志无 Authorization。
- O06：`paidAt` 仅在 PAID 后非空，格式 UTC。
- 并发建单：orderNumber 无重复（唯一约束）。

## 同步点
`02-data-model-er.md` §3.3、`04-invariants.md` A-1..A-6、`06-assumptions-unknowns.md` U-06/U-07/U-10。
