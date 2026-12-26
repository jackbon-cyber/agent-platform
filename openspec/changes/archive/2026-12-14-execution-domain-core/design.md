# Design

## Context

见 `proposal.md` 的 Why。当前状态与约束：

- `agent-platform` 已有 `spi.governance.AgentSession`（record，无 `version`）、`SessionState`（仅 `ACTIVE`/`TERMINATED`）、`AgentSessionStore`、`SessionEvent`/`SessionEventStore` 追加流、`AuditSinkPort`、`McpToolInvokerPort`、`SkillExecutionPort`、`MessageBusPort`。
- 端口在 `spi`、实现在 `adapter`、路由在 `core`；端口标识登记在 `spec.PortImplementationIds` 与 core 的 `PortImplementationCatalog` / `ContractVerificationCatalog`。
- 持久化适配器的迁移脚本在 `agent-platform-adapter/src/main/resources/db/migration/`，现有 `V1`–`V3`。
- 数据库是 PostgreSQL（pgvector 镜像）。
- 上一期的心智状态（`memory.mindstate`）已存在，本设计必须与其划清边界。

架构决策见 `docs/adr/ADR-0012-agent-execution-unit.md`；术语见 `docs/GLOSSARY.md` 第五节。

## Goals / Non-Goals

**Goals**

- 五个领域对象与它们的不可变规则有一个唯一定义处。
- 既有 `AgentSession` 被**扩展**而非复制。
- 迁移脚本在真实 PostgreSQL 上可执行，且内存实现与真实库对同一组契约给出相同结论。
- 为后续四个阶段留下明确的端口与表结构接缝。

**Non-Goals（本阶段不做）**

- 不做幂等键的强制拦截与超时判定流水（阶段 2）。
- 不做检查点恢复守护进程与迟到结果处理（阶段 3）。
- 不做 Trace 大盘、评估流水线（阶段 4）。
- 不做护栏与人工审批（阶段 5）。
- 不引入分布式事务协调器。
- 不把 `AgentState` 当作缓存层（它必须有自己的持久化事实源）。

设计层面的额外边界：**本阶段不改变 HTTP 接口的既有字段语义**，只允许新增字段。

## Decisions

### 决策 1：扩展 `spi.governance.AgentSession`，不新建平行实体

**选择**：在既有 record 上增加 `long revision` 分量（乐观锁版本），并新增终态判定。

**命名说明（实现期发现）**：`AgentSession.version` 已被占用，含义是**智能体版本**（`String`）。乐观锁版本因此命名为 `revision`，避免同名不同义 —— 两个「版本」混用会让「版本冲突」和「智能体升级」变成同一个词。行为与规格一致：每次状态迁移必须匹配当前 `revision`。

**理由**：架构约束 A1 要求先搜索再新建；已存在同名实体时新建平行类型会立刻产生两份会话模型。record 增加分量是**编译期**破坏，旧调用方不会在运行期静默出错。

**放弃的方案**：
- 新建 `execution.AgentSession`：两份会话模型，一致性规则必然漂移。
- 保留原实体、另建一张执行表：会话状态与执行状态分家，「终态不可逆」需要跨两张表判定，锁不住。

**兼容性**：`SessionState` 增加 `COMPLETED`/`FAILED`/`CANCELLED`/`RUNNING` 等执行态时，必须保留 `ACTIVE`/`TERMINATED` 的含义不变，并给出映射（`ACTIVE ↔ RUNNING`，终止族 ↔ 终态族）。

### 决策 2：执行单元作为独立能力域 `execution`，端口落在 spi

**选择**：新增 `spi.execution` 包，端口为 `execution.unit`（领域服务）与 `execution.store`（持久化）。工具调用流水通过装饰既有 `McpToolInvokerPort` / `SkillExecutionPort` 的方式接入，不另造工具端口。

**理由**：工具定义与调用流水分开（见规格），但**工具调用这个动作本身**只有一个入口。再造一个工具端口会让同一件事有两个入口。

**放弃的方案**：把流水写进 `McpToolInvokerPort` 的实现内部 —— 这样每一步工具实现都要重复记账逻辑，违背「扩展点用接口 + 策略」。

### 决策 3：消息复用事件流抽象，但类型化

**选择**：`Message` 作为 `SessionEvent` 的扩展概念（`SessionEventType` 增加消息类事件），并保留独立的 `agent_message` 表以便分页与类型查询。

**理由**：既有 `SessionEvent` 已经是追加流且有 `sequence` 单调递增语义，重新造一个追加流是重复实现。但审计需要按发送方/类型过滤，事件表没有这些列，因此保留独立表并建立关联。

**放弃的方案**：直接往 `session_event` 表加列 —— 消息量大且查询模式不同，会拖慢事件流。

### 决策 4：表结构全部带租户标识，幂等键含租户前缀

见 ADR-0012 修正表第 3 条。唯一约束为 `(tenant_id, idempotency_key)`。

### 决策 5：时间戳由应用侧维护

**选择**：`created_at` / `updated_at` 由应用侧 `Clock` 赋值，不用数据库触发器。

**理由**：适配器已经注入 `Clock`（心智状态适配器同此惯例），应用侧可控时钟让测试能确定性地断言时间行为；`ON UPDATE CURRENT_TIMESTAMP` 是 MySQL 专有语法。

### 决策 6：测试分层

- **契约测试**（`agent-platform-spi` 或 adapter 的 contract 包）：同一组断言跑遍所有实现。
- **真实 PostgreSQL 集成测试**：Docker 可用时执行，不可用时逐条 `Assumptions` 跳过并留计数。
- **领域单元测试**：状态机非法迁移、版本冲突、终态不可逆。

## Risks / Trade-offs

| 风险 | 应对 |
|---|---|
| record 加分量破坏既有调用方 | 全仓搜索所有构造点一次改齐；编译期失败而非运行期；变更影响在 proposal 逐类列出 |
| `SessionState` 枚举扩张导致旧代码 `switch` 不穷尽 | 保留旧值语义；用 `switch` 默认分支兜底并在编译警告下检查 |
| 消息表无 `tenant_id` 索引导致慢查询 | 建 `(tenant_id, session_id, created_at)` 复合索引 |
| 内存实现与 PostgreSQL 实现语义漂移 | 同一组契约测试跑两遍；真实库测试是唯一能发现 NUL 字节/排序差异的地方 |
| 消息表被 UPDATE/DELETE | 迁移脚本不授予该权限；集成测试断言写入后不可改 |
| `AgentState` 膨胀成第二个心智库 | 规格里显式禁止存长期判断；快照字段白名单固定 |
| 阶段 1 未做幂等拦截，可能出现重复副作用 | 本阶段明确标注为已知限制；阶段 2 立即补上唯一约束与拦截 |

## Migration Plan

1. **新增迁移脚本 `V4__agent_platform_execution_unit.sql`**：建表、索引、唯一约束；不修改 `V1`–`V3`。
2. **回滚策略**：`V4` 只新建表与索引，不修改既有表结构；回滚即删除新表。生产环境以备份 + 前向修复为主。
3. **代码发布顺序**：先发布全仓已编译通过的 record 变更（一次性），再发布新端口与适配器。二者在同一版本内交付，避免中间态。
4. **数据迁移**：本阶段无既有数据需要搬迁。

## Open Questions

- `SessionState` 的最终取值集合（是复用 `ACTIVE`/`TERMINATED` 再叠加执行态，还是引入独立的指令级状态）将在实现第一个任务时确定；两种方案都不改变规格中的可观察行为。
- 消息表的保留期与归档策略留给运维文档，不影响本阶段实现。
