# 执行单元落地路线（Execution Unit Roadmap）

> 本文件是**在案记录**：阶段划分、完成标准与待办不会只存在于对话里。
> 每完成一个阶段，必须回来更新状态列，并附上可复现的验证证据。

对应 ADR：`docs/adr/ADR-0012-agent-execution-unit.md`
对应术语：`docs/GLOSSARY.md` 第五节「执行单元」

## 完成标准（每个阶段都必须满足）

- [ ] 单元测试：新增公共方法/类都有 happy path + 失败路径。
- [ ] 契约测试：内存实现与真实 PostgreSQL 实现跑**同一组**断言。
- [ ] 端到端测试：真实数据库（Testcontainers）上跑通，**不允许**用「跳过」冒充通过。
- [ ] 全量回归：`mvn -B -o clean test` 全部模块 `BUILD SUCCESS`。
- [ ] 文档同步：能力有增加时，README / 层文档 / 操作手册 / 接入文档同步更新。
- [ ] 只有以上全部满足，才算该阶段完成。

## 阶段状态

| 阶段 | OpenSpec 变更 | 状态 | 证据 |
|---|---|---|---|
| 1 | `execution-domain-core` | 代码与验证已完成；文档同步待做 | 内存契约 9 条、真实 PostgreSQL 契约 10 条，全量回归 15 模块通过 |
| 2 | `execution-side-effect-safety` | 代码与验证已完成；文档同步待做 | 防重/并发/超时/查证/发件箱共 16 项单元测试；真实 PostgreSQL 发件箱 6 项（0 跳过，含回滚原子性）；adapter 469 项 0 跳过；全量回归 15 模块通过 |
| 3 | `execution-recovery` | 代码与验证已完成；文档同步待做 | 分流/续跑/报告 13 项；迟到处置 7 项；扫描 3 项；真实 PostgreSQL 3 项（0 跳过）；全量回归 15 模块通过 |
| 4 | `execution-observability-eval` | 代码与验证已完成；文档同步待做 | 脱敏 6 项、追踪/度量 8 项、评估 6 项、采集器 3 项；全量回归 15 模块通过 |
| 5 | `execution-guardrails-hitl` | 代码与验证已完成；文档同步待做 | 审批门禁 10 项；真实 PostgreSQL 审批 7 项（0 跳过）；批准不破防重 2 项；全量回归 15 模块通过 |

## 推送纪律（在案）

- 文档可以随时同步到工作区。
- **推送 GitHub 必须等所有阶段任务完成**，并经用户确认后执行。

## 收尾状态（2026-12-14）

五个阶段的代码、测试与文档同步均已完成，全部变更已归档进 `openspec/specs/`：

| 项目 | 结果 |
|---|---|
| 全量回归 | `mvn -B -o clean test` → 15 个模块全部 `BUILD SUCCESS` |
| 测试总数 | **1771 项，0 失败、0 错误、0 跳过** |
| 真实 PostgreSQL 验证 | 执行单元契约、发件箱 6 项、恢复扫描 3 项、审批存储 7 项 —— 均 0 跳过 |
| OpenSpec 校验 | `openspec validate --all` → 5 项通过、0 项失败 |
| 已归档变更 | `execution-domain-core`、`execution-side-effect-safety`、`execution-recovery`、`execution-observability-eval`、`execution-guardrails-hitl` |
| 待办 | **推送 GitHub**（等待用户确认） |

