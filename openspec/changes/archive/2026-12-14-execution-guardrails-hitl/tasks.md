# Tasks

## 1. 风险分级

- [x] 1.1 新增 `spi.guardrails.ToolRiskLevel`（只读 / 需审批 / 高危禁止自动）与 `spi.guardrails.RiskRule`：按工具标识与动作类型判定；验证：发信/扣款/删除需审批，只读不需审批。
- [x] 1.2 规则集中常量化并提供判定理由；验证：每个级别都能给出可读理由，无散落 `if`。

## 2. 审批单生命周期

- [x] 2.1 新增 `spi.guardrails.ApprovalRequest`：待审批 → 批准 / 拒绝，终态不可逆，带期限；验证：批准后拒绝被拒、拒绝后批准被拒。
- [x] 2.2 过期由当前时刻计算而不是后台改写；验证：超过期限后 `isExpired` 为真且状态字段未被篡改。
- [x] 2.3 审计信息：决定人、时刻、说明；验证：拒绝无说明被拒绝。

## 3. 执行门禁

- [x] 3.1 新增 `spi.guardrails.ApprovalGate`：放行判断（已批准且未过期）；验证：未批准、已拒绝、已过期三种情况都不放行。
- [x] 3.2 与幂等边界衔接：批准不破防重；验证：同一步骤批准两次仍只真实调用一次。

## 4. 存储

- [x] 4.1 内存与 PostgreSQL 审批存储（复用 V4 已有的 `agent_hitl_approval` 表）；验证：真实 PostgreSQL 上读写与唯一约束生效。

## 5. 验证与文档

- [x] 5.1 真实 PostgreSQL 集成测试（审批 CRUD、唯一边界、过期判断）；验证：`PgApprovalStoreIntegrationTest` 在 Docker 可用时全部通过（0 跳过）。
- [x] 5.2 全量回归：`mvn -B -o clean test`；验证：全部模块 `BUILD SUCCESS`。
- [x] 5.3 `docs/operations-manual.md`：如何审批、如何查看待审批、过期如何处理。
- [x] 5.4 `README.md` 能力清单同步。
- [x] 5.5 更新 `openspec/changes/EXECUTION-UNIT-ROADMAP.md`，并在全部阶段完成后归档各变更。

## Workflow follow-up

- 全部阶段完成后：同步文档（READM / 操作手册 / 接入文档 / 层文档 / 已知限制）。
- **推送 GitHub 前必须经用户确认**。
