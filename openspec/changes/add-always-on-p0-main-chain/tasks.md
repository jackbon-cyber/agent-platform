# Tasks

## 1. 契约与 Fail-Closed 审批基础

- [ ] 1.1 在 `agent-platform-spi` 新增 `InboundEventStore` / `TurnLeaseStore` / `UserDeliveryStore` 三个存储端口与 `InboundEvent` / `InboundEventStatus` / `TurnLease` / `TurnPriority` / `UserDelivery` 记录类型，并为 `ApprovalStatus` 新增 `EXPIRED` 终态；验证：`openspec validate add-always-on-p0-main-chain` 通过且 SPI 零厂商依赖守卫通过
- [ ] 1.2 扩展 `ApprovalRequest` 增加 `expire(Instant)` 方法（生成 `EXPIRED` 决定记录，决定人为 `system`），扩展 `ApprovalService` 的高危审批 TTL 为 15 秒并在 `find`/`listPending` 中计算过期；验证：SPI 与 server 单元测试覆盖 15 秒到期不放行、既有 1 小时默认 TTL 不破坏

## 2. 内存与 PostgreSQL 存储及契约测试

- [ ] 2.1 追加 `V7__agent_platform_always_on_p0.sql` 迁移：三张新表与 `agent_hitl_approval` 状态约束扩展；验证：真实 PostgreSQL Testcontainers 执行迁移无错
- [ ] 2.2 实现 `InMemoryInboundEventStore`、`InMemoryTurnLeaseStore`、`InMemoryUserDeliveryStore` 与 `PgInboundEventStore`、`PgTurnLeaseStore`、`PgUserDeliveryStore`，并扩展 `InMemoryApprovalStore` / `PgApprovalStore` 的 `EXPIRED` 支持；验证：内存与 PostgreSQL 共用同一组契约测试（重复事件、单租约、插队、序号递增），0 跳过
- [ ] 2.3 更新 `PgApprovalStoreIntegrationTest` 验证 `EXPIRED` 持久化与 `EXPIRED` 决定冲突；验证：真实数据库集成测试通过

## 3. 主链路编排与 REST 入口

- [ ] 3.1 在 `agent-platform-server`（或复用既有服务层）新增 `AlwaysOnMainChainService`：事件去重 → 租约获取/插队 → `ExecutionUnitPort.start` → 高危 15s Fail-Closed 工具门禁 → `SendToUser` 单一出口记账与投递 → 租约释放；验证：happy path + 重复投递 + 租约冲突 + 高危超时拒绝 + 租约回收单元测试
- [ ] 3.2 新增 `AlwaysOnController`：`POST /api/v1/always-on/events`、`GET /api/v1/always-on/sessions/{sessionId}/messages?afterSequence=`、`GET /api/v1/always-on/sessions/{sessionId}/lease`；验证：Spring Boot `RANDOM_PORT` 真实 HTTP 端到端测试

## 4. 端到端与回归验证

- [ ] 4.1 新增真实 HTTP + 真实 PostgreSQL 端到端测试：重复事件只创建一个 Turn、同会话并发单 Turn、用户指令插队、15 秒高危审批过期拒绝、`SendToUser` 序号缺号重拉；验证：全部断言通过，0 跳过
- [ ] 4.2 全量回归、OpenSpec 校验与文档同步；验证：`mvn -B -o clean test` 全模块 `BUILD SUCCESS`，`openspec validate add-always-on-p0-main-chain` 通过，README / GLOSSARY / ADR-0013 一致
