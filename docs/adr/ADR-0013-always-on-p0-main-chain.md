# ADR-0013：常驻 Agent P0 主链路的事件去重、单 Turn 租约与 Fail-Closed 审批

- **状态**：已接受
- **日期**：2026-12-27
- **相关**：ADR-0012（执行单元）、`docs/GLOSSARY.md` 第五节、`openspec/changes/add-always-on-p0-main-chain/`

## 背景

斯坦福 CS146S 的 Grok Bot 架构与文章要求常驻 Agent 做到：**状态永远在服务端、计算环境可重建、主上下文轻量、高风险动作可拦截**。落到 `agent-platform` 时，执行单元（`ExecutionUnitPort`）已经解决「执行到哪、是否重放、崩了怎么救」，但还缺三个入口侧事实：

1. 多渠道事件可能重复投递（网络重试、客户端重试），没有统一去重事实源就会创建重复指令与重复副作用；
2. 同一会话并发到达多个事件会同时修改同一份状态，需要单 Turn 独占与用户新指令插队；
3. 文章要求高风险动作 15 秒内无人批准即默认不执行，而现有 `ApprovalService.DEFAULT_APPROVAL_TTL` 为 1 小时，且审批单无法区分「已拒绝」与「超时未决」。

## 决策

| 决策点 | 选项 | 选定 | 理由 | 不选其他选项的原因 |
|---|---|---|---|---|
| 事件去重 | 各渠道自行去重 / 统一事件去重表 | **统一 `InboundEventStore` 原子唯一约束** | `tenantId + channelType + externalEventId` 唯一，任何渠道重试都不产生第二条指令 | 各渠道自行去重会在跨渠道重投或消费者重启时漏判 |
| 单会话并发 | 乐观锁重试 / 每会话 Turn 租约 | **每会话活跃 Turn 租约 + 优先级插队** | 与文章「同一会话一次只运行一个 Turn」一致；租约超时由恢复扫描回收 | 乐观锁无法保证长 Turn 内状态独占，冲突后重试会重复推理 |
| 审批超时 | 全局 1h / 按风险分级 15s Fail-Closed | **按 `ToolRiskLevel` 分级：HIGH_RISK 15s，其余沿用 1h** | 15s 无响应即拒绝并阻塞工具调用；`ApprovalRequest.expiresAt` 已存在，无需改表 | 全局 15s 会让普通审批过短；全局 1h 对高危不可撤销动作风险过高 |
| 超时未决状态 | 复用 `REJECTED` / 新增 `EXPIRED` | **新增 `EXPIRED` 终态** | 审计能区分「人拒绝」与「无人响应」，避免误判用户意图 | 复用 `REJECTED` 会污染审计语义 |
| 对外出口 | 模型自由文本 / 唯一 `SendToUser` 工具 | **唯一 `SendToUser` 经 Outbox 发件箱** | 无重要进展保持安静；所有对外消息带递增 `sequence`，客户端缺号按数据库重拉 | 自由文本无法审计、去重或保证顺序 |

**明确不做**：不在 P0 引入 Temporal、Firecracker、Python 运行时或 `@GlobalTransactional`。长流程一致性沿用 ADR-0012 的检查点 + 跨重试稳定幂等键 + `UNKNOWN` 禁止自动重放 + Outbox；无 `undo_log` / TCC 日志存储，当前条件不具备 AT/TCC。

## 后果

- 新增 SPI 契约与存储端口在 `agent-platform-spi`，内存/PostgreSQL 实现在 `agent-platform-adapter`，编排在 `agent-platform-runtime`，HTTP 入口在 `agent-platform-server`；分层依赖仍单向。
- `ApprovalStatus` 新增 `EXPIRED` 对所有既有 `PENDING/APPROVED/REJECTED` 枚举消费者向后兼容（新增枚举值，不删改既有值）；调用方需把 `EXPIRED` 视为不可执行的终态。
- 审批 TTL 默认仍为 1 小时；仅显式创建的高危审批单按 15 秒计算，不破坏既有 REST 契约。
