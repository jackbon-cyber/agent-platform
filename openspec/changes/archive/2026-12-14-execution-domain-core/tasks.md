# Tasks

## 1. 扩展既有会话聚合根

- [x] 1.1 给 `spi.governance.AgentSession` 增加 `long revision` 分量与 `isTerminal()` 判定，并在构造校验中拒绝负数版本；验证：`AgentSessionTest` 覆盖版本非负校验、终态判定（`ACTIVE` 非终态，`TERMINATED`/`COMPLETED`/`FAILED`/`CANCELLED` 为终态）与既有字段校验不回归。
- [x] 1.2 扩展 `spi.governance.SessionState`：保留 `ACTIVE` 为唯一非终态，新增 `COMPLETED`/`FAILED`/`CANCELLED`，新增 `isTerminal()`；验证：单元测试断言 `ACTIVE.isTerminal()==false` 且其余四个为 `true`。
- [x] 1.3 让 `AgentSessionStore.update` 支持按版本条件更新（冲突时抛出版本冲突异常），并适配 `InMemoryAgentSessionStore`、`SessionManager`、`FrameworkAgentInvoker` 与所有构造点；验证：`mvn -pl agent-platform-spi,agent-platform-runtime,agent-platform-server -am test -o` 全绿，且并行两线程同版本更新时恰有一个失败。

## 2. 执行事实的领域对象

- [x] 2.1 新增 `spi.execution.InstructionStatus` 与 `spi.execution.Instruction`（含目标、计划、期限、重试次数、状态、版本），状态机只允许 `PLANNING→EXECUTING→VERIFYING→DONE` 及到 `FAILED`/`CANCELLED` 的异常分支；验证：`InstructionStateMachineTest` 覆盖每条合法迁移与至少三条非法迁移抛异常。
- [x] 2.2 新增 `spi.execution.MessageSenderType`、`MessageKind`、`Message`，强制租户/会话/发送方/类型/载荷必填；验证：`MessageTest` 覆盖空载荷与未知发送方被拒绝。
- [x] 2.3 新增 `spi.execution.ToolCallStatus`（唯一定义处：`RUNNING`/`SUCCESS`/`FAILED`/`TIMEOUT`/`UNKNOWN`/`CANCELLED`/`PENDING_APPROVAL`）与 `spi.execution.ToolCallRecord`，含 `tenantId`/`sessionId`/`instructionId`/`stepId`/`toolId`/`attempt`/幂等键；验证：`ToolCallRecordTest` 断言同一逻辑步骤在不同 `attempt` 下幂等键相同、不同租户下不同。
- [x] 2.4 新增 `spi.execution.AgentStateSnapshot`（计划游标、业务变量、待处理调用标识、`checkpointVersion`），构造时禁止承载长期心智判断字段；验证：`AgentStateSnapshotTest` 覆盖版本非负与字段白名单。

## 3. 执行单元的端口与领域服务

- [x] 3.1 新增 `spi.execution.ExecutionUnitPort`（`PORT_ID = "execution.unit"`），提供创建执行、推进指令、登记调用、写快照等用例方法；验证：端口契约测试 `ExecutionUnitContractTest` 覆盖正向链路与终态拒绝。
- [x] 3.2 新增 `spi.execution.store.ExecutionStore`（会话、指令、消息、调用记录、快照的读写与分页）；验证：契约测试断言分页不整体加载消息。
- [x] 3.3 在 `spec.PortImplementationIds` 登记 `execution.unit.in-memory` 与 `execution.unit.postgres`，并在 core 的 `PortImplementationCatalog` / `ContractVerificationCatalog` 同步登记；验证：既有 `PortIdentifierConsistencyTest` 通过。

## 4. 适配器与持久化

- [x] 4.1 新增内存实现 `adapter.execution.memory.InMemoryExecutionUnitAdapter`；验证：跑通第 3 组的全部契约测试（9 条，0 跳过）。
- [x] 4.2 新增迁移脚本 `agent-platform-adapter/src/main/resources/db/migration/V4__agent_platform_execution_unit.sql`：`agent_session`（含 agent_version 与 revision）、`agent_instruction`、`agent_message`、`tool_call_record`、`agent_state`、`outbox_event`、`agent_hitl_approval`，全部含 `tenant_id`，`tool_call_record` 含 `(tenant_id, idempotency_key)` 唯一约束与 `(status, deadline_at)` 索引，`agent_message` 不授予 UPDATE/DELETE；验证：在真实 PostgreSQL 16 上执行脚本成功，索引与约束由断言确认存在。
- [x] 4.3 新增 PostgreSQL 实现 `adapter.execution.postgres.PostgresExecutionUnitAdapter`（存储 `PgExecutionStore`），时间戳由注入的 `Clock` 维护；验证：同一组契约测试在真实 PostgreSQL 上通过（10 条，0 跳过；Docker 不可用时逐条跳过并留计数，且不登记为已验证）。

## 5. 集成

- [x] 5.1 把执行单元接入能力装配点，使部署配置能选中 `execution.unit`；验证：`PortImplementationCatalogTest`、`PortIdentifierConsistencyTest` 与 `ContractVerificationCatalogTest` 通过。
- [x] 5.2 全量回归：`mvn -B -o clean test`；验证：15 个模块全部 `BUILD SUCCESS`（RocketMQ 集成测试一次容器超时，单独重跑 3/3 通过）。

## 6. 文档同步（能力新增必须同步）

- [x] 6.1 更新 `README.md` 的能力介绍：执行单元是什么、解决什么、与心智状态的分工；验证：README 中的端口标识与 `PortImplementationIds` 一致，`ReadmeConsistencyTest` 通过。
- [x] 6.2 更新 `docs/layers/L04-main-agent-orchestration.md`（执行单元归属）与 `docs/layers/README.md`（端口归属说明）；验证：`DocumentationConsistencyTest` 通过。
- [x] 6.3 更新用户操作手册 `docs/operations-manual.md`：如何查看执行状态、如何处置 `UNKNOWN` 调用、如何纠正/取消；验证：手册中每条命令与配置键都能在仓库中找到对应实现。
- [x] 6.4 更新接入文档 `docs/secondary-development.md` 与 `docs/onboarding-guide.md`：接入 `execution.unit` 端口的配置样例、迁移脚本执行方式、契约测试如何复用；验证：文档中的配置样例可被 `ConfigWizardPageContractTest` / 配置校验接受。
- 上传到 GitHub：合并 `feature/agent-execution-unit` 到 `main` 并推送（需用户确认）。

## Workflow follow-up

- 归档前运行 `verify-e2e` 并等待用户确认。
- 阶段 2 `execution-side-effect-safety` 依赖本阶段完成。
