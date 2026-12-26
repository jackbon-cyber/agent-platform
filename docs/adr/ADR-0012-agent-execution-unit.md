# ADR-0012：Agent 执行单元的领域边界与落地位置

- **状态**：已接受
- **日期**：2026-12-14
- **相关**：ADR-0001（端口在 spi）、ADR-0007（分层 vs 部署单元）、ADR-0011（心智状态端口）

## 背景

一次 Agent 执行在生产环境里会遇到四类异常：进程崩溃、工具超时、重复调度、并发覆盖。
现有平台已经有会话（`spi.governance.AgentSession`）与事件流（`SessionEvent`），
但**没有**「任务状态机」「工具调用流水」「恢复快照」这三类执行事实，
因此「任务执行到哪了」「工具是否重复调了」「失败从哪恢复」无法从既有模型回答。

材料给出了一套 DDD 方案（AgentSession 聚合根 + Instruction / Message / ToolCallRecord / AgentState）。
本 ADR 记录**把它落在哪里、修正了什么、以及为什么不另开工程**。

## 决策

### 1. 落在 `agent-platform` 内，不另开工程

`agent-platform` 已拥有全部落点所需的既有抽象：

| 需要的能力 | 既有抽象 |
|---|---|
| 会话标识与状态 | `spi.governance.AgentSession` / `SessionState` |
| 事件追加流 | `SessionEvent` / `SessionEventStore` |
| 审计出口 | `spi.audit.AuditSinkPort` |
| 工具调用 | `spi.orchestration.McpToolInvokerPort` / `SkillExecutionPort` |
| 消息 | `spi.message.MessageBusPort` |
| 关系库持久化 | `agent-platform-adapter` 的 `db/migration` |

另开工程会立刻产生**第二份会话模型**与两套一致性规则，
正是本方案要消除的「乱套」。按架构约束 A1（先搜索再新建），必须扩展既有抽象。

### 2. 它是横切的限界上下文，不是「第 18 层」

17 层是**能力切分**（可替换边界），执行单元是**领域切分**（一致性边界），两者正交。
家安在第 4 层（主 Agent 编排），端口分别落在：

| 执行概念 | 层 | 处置 |
|---|---|---|
| AgentSession 聚合根（加 version） | L04 | 扩展既有实体 |
| Instruction 状态机 | L04 | 新建端口 |
| Message 追加流 | L03 / L04 | 复用 `SessionEventStore` 抽象 |
| ToolCallRecord 流水 | L09 / L06 | 组合在既有工具端口外侧 |
| AgentState 快照 | L04 | 新建端口 |
| Outbox 事件 | L16 | 扩展 `AuditSinkPort` 侧 |
| Guardrails / HITL | L15 | 复用 `ThreatScannerPort` / `PermissionPolicy` |
| Trace / 成本 / 评估 | L17 / L14 | 复用 `MetricsSourcePort` / `EvalDatasetPort` |

### 3. 与心智状态的分工（不冲突，但必须写死边界）

两者是不同限界上下文：心智状态回答「怎么想、记得什么」，执行单元回答「做到哪、崩了怎么救」。

| 概念 | 归属 | 生命周期 | 事实源 |
|---|---|---|---|
| MindState | 心智状态 | 跨会话、长期 | `agent_platform_mind_state` |
| Message | 执行单元 | 单会话、只追加 | `agent_message` |
| AgentState | 执行单元 | 单指令、可覆盖 | `agent_state` |

**两条硬约束**：

1. `AgentState` **不得**存长期判断（如「用户偏好喝茶」）—— 恢复快照是执行视图，不是第二个心智库。
2. 依赖**单向**：执行单元可读心智状态用于推理；`AgentState` **不得**写回心智状态。

### 4. 对材料的修正（逐条）

材料是通用工程方案，直接照抄会在本平台产生缺陷。以下为**采纳的修正版**：

| # | 材料原样 | 问题 | 修正 |
|---|---|---|---|
| 1 | `idempotencyKey = session+instruction+step+attempt` | `attempt` 每次重试都变 → 新键 → 唯一约束失效 → **副作用照样重复** | 键 = `tenantId+sessionId+instructionId+stepId+toolId`（跨重试稳定）；`attempt` 作独立计数列 |
| 2 | MySQL DDL（`datetime`/`json`/`ENGINE=InnoDB`/`ON UPDATE CURRENT_TIMESTAMP`） | 平台是 PostgreSQL | `timestamptz` / `jsonb`；去掉引擎与 `ON UPDATE`，时间戳由应用侧或触发器维护 |
| 3 | `tool_call_record`、`agent_message` 无 `tenant_id` | 与材料自己的「租户隔离」横切约束矛盾；跨租户幂等键可能撞车 | 加 `tenant_id` 并纳入唯一键前缀与索引 |
| 4 | `agent_state.checkpoint_version` 只存不校验 | 旧快照会覆盖新状态（材料自己列的坑） | 更新必须 `WHERE checkpoint_version = ?` |
| 5 | `tool_call_record` 无 `step_id` | 幂等键的组成要素在表中不存在 | 加 `step_id` |
| 6 | 缺 `deadline_at` 与 `(status, deadline_at)` 索引 | 恢复守护只能全表扫描 | 加列 + 复合索引 |
| 7 | `agent_trace_span` 存完整 Prompt 原文 | 隐私与密钥泄露风险；且与后文「记录 prompt 版本」自相矛盾 | 默认只存摘要/哈希 + 引用与 `prompt_version_id`，原文按需开启并脱敏、有保留期 |
| 8 | `agent_eval_task.agent_version` 混合模型与 Prompt 版本 | 退化时无法归因 | 拆成 `model_version` 与 `prompt_version_id` |
| 9 | ToolCallRecord 状态枚举多处不一致（含 `PENDING_APPROVAL`/`CANCELLED`） | 同一概念多个定义处 | 单一定义处（枚举类），全项目引用 |
| 10 | 乐观锁「失败重试 3 次」 | 盲目重放同一条更新会覆盖并发结果 | 重试必须**重新加载 → 重新判定状态机 → 再提交** |
| 11 | 有 Outbox / HITL 叙述但无 DDL | 缺「事件不丢」与「高危动作要人批」的落点 | 补 `outbox_event`、`agent_hitl_approval` 两表 |
| 12 | `agent_message` 只靠约定「不修改」 | 约定迟早被绕过 | 数据库层不授予 UPDATE/DELETE（或以触发器拒绝） |

### 5. 分阶段落地（一个阶段一个可归档变更）

| 阶段 | 变更名 | 内容 |
|---|---|---|
| 1 | `execution-domain-core` | 五个领域对象 + 迁移脚本 + 正向链路 |
| 2 | `execution-side-effect-safety` | 稳定幂等键 + 唯一约束 + 超时判 UNKNOWN + 乐观锁重试 |
| 3 | `execution-recovery` | Checkpoint + 恢复守护 + 迟到结果 + 终态不可逆 |
| 4 | `execution-observability-eval` | Trace Span + 三张大盘 + 评估流水线 |
| 5 | `execution-guardrails-hitl` | 输入输出护栏 + 高危审批 + Prompt 版本化 |

阶段间有依赖：阶段 3 的恢复测试依赖阶段 2 的幂等语义，因此**不得跳过阶段 2 直接进阶段 3**。

## 后果

**正面**：执行事实进入既有会话模型；幂等与恢复成为同一套模型上的自然能力；审计从「一坨消息数组」变成可分类型的事实。

**代价**：需要给既有 `AgentSession` 加 `version` 字段（影响 `InMemoryAgentSessionStore`、`SessionManager` 与相关测试）；`agent_message` 的权限收紧需要 DBA 配合。

**不做**：不在本期引入分布式事务协调器；跨 Agent 协作复用既有 `SubAgentExecutorPort`，不共享 `AgentState`。

## 落地中发现问题时的处置

按规格驱动流程的纪律：**回上游修，不向下游凑合**。

1. 实现期发现规格漏洞 → 先复现（诊断动作）→ 若结论改变需求，回 `to-spec` 修 artifact 并重跑 `validate`，不在代码里偷偷绕过。
2. 已归档的变更若要改语义 → 开新变更，**不改归档内容**。
3. DDL 与领域模型的偏差以本 ADR 的修正表为准；如需再改，先更新本 ADR。
