# 施工单：2026-12-27-add-always-on-p0-main-chain

对应 OpenSpec 变更：`openspec/changes/add-always-on-p0-main-chain/`

## 文件级步骤

### 组 1：契约与 Fail-Closed 审批基础

1. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/InboundEvent.java`
   - record：`eventId, tenantId, channelType, externalEventId, sessionId, trustLevel, payload, receivedAt`
   - 紧凑构造校验必填；`trustLevel` 用 `InboundEventSourceTrust` 枚举（`USER_DIRECT`、`UNTRUSTED_EXTERNAL`、`AGENT_PEER`）。
2. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/InboundEventStore.java`
   - `InboundEvent register(InboundEvent)`：唯一约束 `tenant+channel+externalEventId`，冲突返回既有事件并附 `duplicate=true` 结果。
   - 使用 `InboundEventRegistration(InboundEvent event, boolean duplicate)` record。
3. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/TurnLease.java`
   - record：`leaseId, tenantId, sessionId, instructionId, owner, priority, acquiredAt, expiresAt, releasedAt`
   - `isActive(Instant)`、`release(Instant)`；`TurnPriority` 枚举 `NORMAL`、`USER_INTERRUPT`。
4. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/TurnLeaseStore.java`
   - `Optional<TurnLease> activeLease(tenantId, sessionId, Instant now)`；
   - `TurnLease acquire(TurnLease lease, Instant now)`：原子唯一活跃租约；`USER_INTERRUPT` 只在当前租约过期时可抢占；
   - `TurnLease release(tenantId, sessionId, leaseId, Instant now)`；
   - `List<TurnLease> expiredLeases(Instant now)`。
5. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/UserDelivery.java`
   - record：`eventId, tenantId, sessionId, sequence, payload, toolCallId, createdAt`
6. `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/inbound/UserDeliveryStore.java`
   - `UserDelivery append(...)` 分配单调递增 sequence；`List<UserDelivery> messages(tenantId, sessionId, afterSequence, limit)`；`Optional<UserDelivery> findByEventId(...)`。
7. `agent-platform-spi/.../guardrails/ApprovalStatus.java`
   - 新增 `EXPIRED`；`isDecided()` 仍为非 PENDING 返回 true。
8. `agent-platform-spi/.../guardrails/ApprovalRequest.java`
   - 新增 `expire(Instant at)` 返回 `EXPIRED` record（`decidedBy="system"`, `decisionNote="超时未决，Fail-Closed 默认拒绝"`）。
9. `agent-platform-server/.../service/ApprovalService.java`
   - 新增常量 `HIGH_RISK_APPROVAL_TTL = Duration.ofSeconds(15)`；
   - `request()` 对 `HIGH_RISK` 取 15 秒（调用方未显式指定 expiresAt 时）；
   - `find()` 与 `listPending()` 对 `PENDING && isExpired(now)` 计算为 `EXPIRED`（不改库、不假造决定时刻）。

### 组 2：内存与 PostgreSQL 存储

10. `agent-platform-adapter/.../execution/memory/InMemoryInboundEventStore.java`（含 `synchronized` 原子注册）。
11. `agent-platform-adapter/.../execution/memory/InMemoryTurnLeaseStore.java`（含过期自动回收 + USER_INTERRUPT 排队语义）。
12. `agent-platform-adapter/.../execution/memory/InMemoryUserDeliveryStore.java`（per-session sequence 从 1 递增）。
13. `agent-platform-adapter/.../execution/postgres/PgInboundEventStore.java`、`PgTurnLeaseStore.java`、`PgUserDeliveryStore.java`（真实 JDBC，复用 `PgVectorLongTermStore.ConnectionProvider` 与 `TenantResolver`）。
14. `agent-platform-adapter/src/main/resources/db/migration/V7__agent_platform_always_on_p0.sql`。
15. `agent-platform-adapter/.../execution/memory/InMemoryApprovalStore.java` 与 `.../postgres/PgApprovalStore.java`：支持 `EXPIRED` 状态及决定冲突。

### 组 3：主链路编排与 REST

16. `agent-platform-server/.../service/AlwaysOnMainChainService.java`：事件去重 → 租约 → `ExecutionUnitPort.start/advance` → 15s 审批门禁 → `SendToUser` → 释放租约（每个私有方法 ≤ 80 行）。
17. `agent-platform-server/.../web/AlwaysOnController.java`：`POST /api/v1/always-on/events`、`GET /api/v1/always-on/sessions/{sessionId}/messages?afterSequence=`、`GET /api/v1/always-on/sessions/{sessionId}/lease`。

### 组 4：测试与验证

18. SPI 单元测试：`ApprovalRequestExpireTest`（happy + failure）。
19. Adapter 契约测试：`AlwaysOnStoreContract.java` + `InMemoryAlwaysOnStoreContractTest.java` + `PgAlwaysOnStoreContractTest.java`（真实 PostgreSQL，0 跳过）。
20. Server 单元测试：`AlwaysOnMainChainServiceTest.java`（happy + 重复事件 + 单 Turn + 15s 拒绝 + 序号重拉）。
21. Server 端到端：`AlwaysOnRestApiTest.java`（真实 Spring Boot RANDOM_PORT + HTTP）。
22. 全量回归 `mvn -B -o clean test` 与 `openspec validate add-always-on-p0-main-chain`。

## 验收断言

- 同一 `(tenantId, channelType, externalEventId)` 并发投递两次，只创建一个 `InboundEvent` 与一个 Turn。
- 同会话第二个事件无法取得活跃租约；用户新指令在租约释放后优先执行；过期租约可回收。
- `HIGH_RISK` 动作 15 秒无决定 → `EXPIRED` 且工具不被调用；已有 `DEFAULT_APPROVAL_TTL` 场景不受影响。
- `SendToUser` 连续三次投递 sequence = 1,2,3；`afterSequence=1` 只返回后两条；重复 `eventId` 不生成新消息。
