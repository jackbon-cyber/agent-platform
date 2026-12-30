# Design

## Context

`agent-platform` 已有 17 层 SPI、`ExecutionUnitPort`（检查点 / 跨重试稳定幂等键 / `UNKNOWN` 禁止重放 / Outbox / 恢复扫描）与 `ApprovalService`（有效期按当前时刻计算、决定不可逆、并发 409）。本次只补常驻 Agent 主链路的入口与出口：

- 渠道事件去重与会话归属；
- 每会话 Turn 独占与用户新指令插队；
- `SendToUser` 单一对外出口与顺序序号；
- 高危审批 15 秒 Fail-Closed。

分层依赖保持 `server（REST）→ runtime（编排）→ core → adapter（存储/后端）→ spi（零框架契约）`，不新建第二套会话与状态机。详见 `docs/adr/ADR-0013-always-on-p0-main-chain.md`。

## Goals / Non-Goals

**Goals:**

- 事件去重、Turn 租约、`SendToUser` 与审批超时均可在真实 PostgreSQL + 真实 HTTP 上端到端验证。
- 内存实现与 PostgreSQL 实现共享同一组契约断言。
- 高危审批到期按 Fail-Closed 阻塞调用，审计可区分「人拒绝」与「超时未决」。

**Non-Goals:**

- 不引入 Temporal、Firecracker、Python 运行时、Slack/邮件真实第三方接入或模型训练。
- 不引入 `@GlobalTransactional`；无 `undo_log` / TCC 日志存储，当前条件不具备 AT/TCC。
- 不改造既有 `ExecutionUnitPort` 的已发布方法签名。

## Decisions

| 决策点 | 选定 | 理由 | 放弃的选项 |
|---|---|---|---|
| 事件去重 | `InboundEventStore` 唯一约束 `(tenant_id, channel_type, external_event_id)` + 插入即返回既有事件 | 原子保证，避免先查后插并发窗口；与 `PgApprovalStore` 的条件更新口径一致 | 各渠道本地缓存去重（重启即失效） |
| 事件 → 指令 | 仅当事件被路由为「新目标」且会话无活跃 Turn 时，由 `AlwaysOnMainChain` 通过 `ExecutionUnitPort.start` 创建指令 | 复用既有执行单元事实源，不新增第二份任务表 | 独立任务队列服务（状态分裂） |
| Turn 租约 | `TurnLeaseStore` 按 `(tenant_id, session_id)` 唯一活跃租约；`priority=USER_INTERRUPT` 插队，其他事件排队或合并；租约含 `expires_at` | 与文章「同一会话一次只处理一个 Turn」一致；崩溃可由 `RecoveryScanScheduler` 回收 | 乐观锁重试（无法保证长 Turn 独占） |
| 对外出口 | `SendToUser` 调用经 `ExecutionUnitPort.registerCall/completeCall` 记账，再把 `OutboxEvent` 落库；`sequence` 由数据库 `nextval` 或原子计数分配 | 单一出口、可审计、至少一次投递，客户端按序号缺号重拉 | 模型自由文本直出（不可审计/不可排序） |
| 15s Fail-Closed | 沿用 `ApprovalRequest.expiresAt` 与 `ApprovalStatus.EXPIRED`；门禁按 `riskLevel == HIGH_RISK` 用 15 秒窗口，到期即视为 `EXPIRED` 并阻塞工具 | 不改既有 1 小时默认 TTL，向后兼容；过期由当前时刻计算，不依赖后台定时任务 | 全局 1 小时（对高危过长）；后台任务改写状态（任务停摆会漏判） |
| 测试策略 | 单元（ SPI + 内存）→ 契约（内存与 PostgreSQL 同断言）→ Spring Boot `RANDOM_PORT` 真实 HTTP + 真实 PostgreSQL 端到端 | 证明「人能真的通过 HTTP 介入」与真实数据库唯一约束，而非 mock | 仅 mock 控制器（无法发现并发/约束问题） |

### 核心数据模型（V7 迁移，仅追加）

| 表 | 关键约束 |
|---|---|
| `agent_inbound_event` | `id`, `tenant_id`, `channel_type`, `external_event_id`, `session_id`, `trust_level`, `payload`, `received_at`；唯一 `(tenant_id, channel_type, external_event_id)` |
| `agent_turn_lease` | `tenant_id`, `session_id`, `instruction_id`, `owner`, `priority`, `acquired_at`, `expires_at`, `released_at`；部分唯一索引 `WHERE released_at IS NULL` |
| `agent_user_delivery` | `tenant_id`, `session_id`, `event_id`, `sequence`, `payload`, `tool_call_id`, `created_at`；唯一 `(tenant_id, session_id, sequence)` 与 `(tenant_id, session_id, event_id)` |
| `agent_hitl_approval`（V7 追加） | `ck_hitl_status` 扩展为 `PENDING/APPROVED/REJECTED/EXPIRED`；`EXPIRED` 行记录决定人为 `system` |

### 主链路时序

```text
POST /api/v1/always-on/events
  → InboundEventStore.register（唯一约束去重；不可信来源标记）
  → TurnLeaseStore.acquire（同会话单 Turn；USER_INTERRUPT 插队）
  → ExecutionUnitPort.start / advance（复用既有检查点与幂等键）
  → Harness ToolGate（HIGH_RISK 15s Fail-Closed；其他沿用既有审批）
  → SendToUserTool（ExecutionUnitPort 记账 + Outbox + sequence）
  → TurnLeaseStore.release
```

## Risks / Trade-offs

- **[风险] 15 秒窗口对异步人工审批可能偏短** → 缓解：仅作用于 `HIGH_RISK`，其余保持 1 小时；超时后重新申请即可，不静默放行。
- **[风险] 每会话单 Turn 在长任务中降低吞吐** → 缓解：用户新指令插队、Helper 与重工具交给子 Agent，主 Turn 只保留轻量状态。
- **[风险] 发件箱「至少一次」导致重复通知** → 缓解：`agent_user_delivery` 唯一事件标识 + 单调递增 `sequence`，客户端按序号缺号重拉并去重。
- **[风险] `EXPIRED` 新增枚举影响既有 `switch` 消费者** → 缓解：全仓检索无穷举 switch 消费 `ApprovalStatus`；调用方把 `EXPIRED` 视为不可执行终态。

## Migration Plan

1. 追加 `V7__agent_platform_always_on_p0.sql`（全部 `CREATE TABLE IF NOT EXISTS` / `ALTER ... IF EXISTS`，不改历史迁移）。
2. 旧库升级：执行 V7 后，`EXPIRED` 仅由新门禁产生；历史行无需回填。
3. 回滚：停止新入口调用，删除新表与新枚举代码；既有执行单元与审批数据不受影响。

## Open Questions

无。渠道真实第三方接入（Slack/邮件/电话）与 microVM 属于 P1/P2，已在 proposal 中明确排除。
