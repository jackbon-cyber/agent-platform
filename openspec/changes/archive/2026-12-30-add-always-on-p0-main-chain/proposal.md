# Proposal

## Why

常驻 Agent（Always-on）要求「状态永远在服务端、计算环境可重建」：多渠道事件随时触发、跨故障续跑、无人值守时高风险动作默认拒绝。现有 `ExecutionUnitPort` 已解决检查点、稳定幂等键与副作用防重，但入口侧仍缺统一事件去重、单会话 Turn 独占与 15 秒 Fail-Closed 审批，同一事件重投或并发到达会产生重复指令与写冲突。

## What Changes

- 新增渠道事件归一化与原子去重：以 `tenantId + channelType + externalEventId` 唯一约束保证重复投递不创建第二条指令，并记录来源可信度（不可信来源标记）。
- 新增每会话 Turn 租约：同一会话至多一个活跃 Turn；用户新指令可插队，其他事件排队或合并；租约超时后可由恢复扫描回收。
- 新增唯一对外出口 `SendToUser` 工具：经发件箱投递，携带单调递增 `sequence` 与客户端事件 ID；客户端发现缺号按数据库重拉。
- 扩展 HITL 为分级 Fail-Closed：高危动作审批默认 15 秒有效，到期自动计算为 `EXPIRED` 终态并阻塞工具调用；审批决定仍不可逆、并发决定仍返回 409。
- 新增真实 HTTP 端到端验证（真实 Spring 上下文 + 真实 PostgreSQL 存储），覆盖去重、单 Turn 抢占/插队、`SendToUser` 顺序与 15 秒拒绝。

## Capabilities

### New Capabilities
- `execution/inbound-event`: 渠道事件归一化、原子去重、会话归属与来源可信度标记。
- `execution/turn-lease`: 每会话单 Turn 独占、用户新指令插队、租约过期回收。
- `execution/user-delivery`: 唯一对外出口 `SendToUser`、发件箱投递与顺序序号。

### Modified Capabilities
- `execution/guardrails-hitl`: 新增高危动作 15 秒 Fail-Closed 审批、超时 `EXPIRED` 终态与按风险分级 TTL。

## Impact

- 受影响模块：`agent-platform-spi`（新契约与 `ApprovalStatus.EXPIRED`）、`agent-platform-adapter`（内存与 PostgreSQL 存储）、`agent-platform-runtime`（主链路编排）、`agent-platform-server`（REST 入口与端到端测试）、`docs/GLOSSARY.md`、`docs/adr/ADR-0013-always-on-p0-main-chain.md`。
- 向后兼容：新增枚举值与新接口不破坏既有 `PENDING/APPROVED/REJECTED` 消费者；默认审批 TTL 仍为 1 小时，仅高危审批单显式采用 15 秒。
- 调用方需配合：事件入口须提供 `externalEventId` 与 `channelType`；客户端按 `sequence` 缺号重拉；调用方须把 `EXPIRED` 视为不可执行终态。
- 不引入 Temporal、Firecracker、Python 运行时或 `@GlobalTransactional`；长流程一致性仍由 ADR-0012 的执行单元负责。
