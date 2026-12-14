# Proposal

## Why

阶段 1 建立了执行事实的领域模型与持久化，但**防重仍只靠一次「先查再插」**：两个并发请求可以同时查到「不存在」，然后各自真实调用一次外部工具。邮件因此被发两遍、款项被扣两次。

同时，「超时」与「失败」在调用侧还没有落成分歧处置：超时意味着**外部动作可能已经发生**，自动重放就是重复副作用；而可确认失败的调用白等一轮重试也没道理。

本变更把「不产生重复副作用」从**约定**变成**结构**：幂等键在调用边界强制，未知结果必须先查证，重试有界且可解释，事件与业务数据同事务落库。

## What Changes

- 新增工具调用装饰器 `IdempotentToolInvoker`：以幂等键为界，**同一逻辑步骤至多真实调用一次**；重复请求返回既有记录。
- 新增有界重试策略 `RetryPolicy`：只有 `FAILED` 允许自动重放；`TIMEOUT` 归为 `UNKNOWN`；`UNKNOWN` 必须走查证（`ToolCallProbe`）或转人工，**禁止自动重放**。
- 新增 `ToolCallResolution`：对 `UNKNOWN` 调用的三种处置 —— 查证确认成功、查证确认未发生（可重试）、无法查证（转人工审批）。
- 新增发件箱 `OutboxEvent` 与 `OutboxStore`：事件与业务事实在**同一事务**里落库，由投递器扫表推送，消除「数据库提交了、MQ 没发出去」的双写窗口。
- 新增 `OptimisticRetry`：版本冲突后**重新加载并重新判定**，而不是原样重放；重试次数有上限。
- 补充迁移脚本的授权与索引（发件箱投递器所需）。
- 补充契约断言：并发重复登记只产生一条流水；`UNKNOWN` 不得被自动重放；发件箱事件不丢不重。

## Capabilities

### New Capabilities

- `execution/side-effect-safety`: 外部副作用的安全性保证（幂等调用边界、未知结果处置、有界重试、发件箱投递）。

### Modified Capabilities

（无：`execution/execution-unit` 的主规格尚未归档，本变更只在新能力里补充安全语义。）

## Impact

**受影响的既有代码**

| 类 / 接口 | 影响 |
|---|---|
| `spi.execution.ExecutionUnitPort` | 新增 `invokeTool`、`resolveUnknownCall`、`publish` 等用例方法（仅新增，旧方法不变） |
| `spi.execution.ToolCallStatus` | 语义不变；`TIMEOUT` 的映射在服务层完成 |
| `adapter.execution.*` | 新增装饰器与发件箱投递器 |
| `db/migration/V5__agent_platform_outbox_dispatch.sql` | 新增（不改 V1–V4） |

**向后兼容性**：全部为新增类型与新增方法，既有调用方不需要修改。

**新增依赖**：无（继续使用 JDK 与既有 PostgreSQL 驱动）。
