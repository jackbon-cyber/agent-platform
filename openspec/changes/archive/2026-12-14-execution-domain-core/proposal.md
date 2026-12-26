# Proposal

## Why

Agent 在生产环境里一旦遇到进程崩溃、工具超时、重复调度，任务就会「烂尾」或「乱套」：重启后不知道执行到哪一步、超时后的自动重试造成重复副作用、取消与结果回写并发时互相覆盖、审计时只剩一坨分不清来源的消息数组。

平台目前有会话（`AgentSession`）与事件流（`SessionEvent`），但**没有**任务状态机、工具调用流水、恢复快照这三类执行事实，因此「执行到哪了 / 工具是否重复调了 / 失败从哪恢复」无法从既有模型回答。本变更建立这套执行单元的领域模型，作为后续幂等、恢复、可观测、审批四个阶段的地基。

## What Changes

- 扩展既有 `spi.governance.AgentSession`：增加 `version` 乐观锁与终态不可逆规则（**BREAKING**：构造参数增加 `version`，既有实现与测试需同步）。
- 新增 `Instruction` 任务状态机：`PLANNING → EXECUTING → VERIFYING → DONE`，异常分支 `FAILED` / `CANCELLED`；非法迁移必须抛异常。
- 新增 `Message` 类型化消息事实：发送方（用户/模型/工具/系统/对等 Agent）+ 消息类型 + 载荷，**只追加**。
- 新增 `ToolCallRecord` 调用流水：与工具定义分离，含 `stepId`、`attempt`、**跨重试稳定**的幂等键、超时时可进入 `UNKNOWN`。
- 新增 `AgentState` 恢复快照：计划游标、业务变量、待处理调用标识、`checkpointVersion`（更新必须带版本条件）。
- 新增 PostgreSQL 迁移脚本 `V4__agent_platform_execution_unit.sql`：五张业务表 + 发件箱 + 审批表，全部带 `tenant_id`，`agent_message` 收紧写权限。
- 新增内存态与 PostgreSQL 两套适配器，以及契约测试。

## Capabilities

### New Capabilities

- `execution/execution-unit`: 一次 Agent 执行的一致性边界与执行事实（会话聚合根、指令状态机、消息事实、调用流水、恢复快照），以及它们的持久化与契约。

### Modified Capabilities

（无：`openspec/specs/` 目前为空，本变更不修改既有能力规格。对 `AgentSession` 的改动属于新增能力内部对既有 SPI 类型的扩展，未建立过主规格。）

## Impact

**受影响的既有代码**

| 类 / 接口 | 影响 |
|---|---|
| `spi.governance.AgentSession` | 增加 `version` 分量（BREAKING） |
| `spi.governance.store.AgentSessionStore` | `update` 需支持按版本条件更新 |
| `runtime.store.InMemoryAgentSessionStore` | 适配新构造参数与版本校验 |
| `runtime.session.SessionManager` | 创建时初始化版本；更新时处理版本冲突 |
| `server.web.SessionController` | 响应的会话视图可能新增版本字段（向后兼容，仅新增） |
| `adapter.FrameworkAgentInvoker` | 读取会话时的构造参数适配 |
| `server.SessionLifecycleTest` 等测试 | 需同步新构造参数 |

**向后兼容性**：`AgentSession` 是 record，新增分量后旧调用方**编译期即失败**（而非运行期静默出错），这是有意为之。HTTP 接口只新增字段，旧客户端不受影响。

**新增依赖**：无（继续使用 JDK 与既有 PostgreSQL 驱动）。

**数据库**：新增迁移脚本 `V4`，不改既有 V1–V3。
