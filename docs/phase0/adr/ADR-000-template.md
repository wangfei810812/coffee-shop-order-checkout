# ADR-000 · 架构决策记录模板

> 复制本文件为 `ADR-NNN-short-title.md` 后填写。每条决策须能在 60 分钟讨论里讲出"背景→选项→选择→代价→验证"。

---

## 状态

`[Proposed | Accepted | Superseded | Deprecated]`

## 背景（Context）

- 哪条业务规则/验收用例要求了它？引用原文位置。
- 哪些约束同时作用（预算、时间盒、可复现性、可讲解性）？
- 哪些是 UNKNOWN（`06-assumptions-unknowns.md` 的 ID）？

## 决策（Decision）

一句话陈述选了什么。

## 备选方案（Alternatives considered）

| 方案 | 优点 | 缺点 | 未选原因 |
|---|---|---|---|
| A | | | |
| B | | | |

## 代价与后果（Consequences）

**正面**
-
**负面 / 需缓解**
-
**明确不做什么（范围边界）**
-

## 验证方式（Validation）

- 对应哪条 `07-expected-results.md` 用例？
- 独立 DB 断言是什么（闭库重开后核对哪些字段/typeof）？
- 什么情况下本决策需要被 Superseded？

## 来源与同步点

- 原文：
- 同步更新清单（若改）：`01-contract-matrix.md` / `02-data-model-er.md` / `03-state-machine.md` / `04-invariants.md` / `05-idempotency-canonicalization.md` / `06-assumptions-unknowns.md` / 后续 OpenAPI、源码、测试、README、manifest
