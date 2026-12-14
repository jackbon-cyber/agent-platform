# Tasks

## 1. 超期调用分流

- [x] 1.1 新增 `spi.execution.recovery.StaleCallKind`（可续 / 需查证 / 需人工 / 忽略）与分流规则；验证：单元测试逐项覆盖各状态的分流结果，且未知态永不被归为「可续」。
- [x] 1.2 新增 `spi.execution.recovery.StaleCallScanner`：依赖 `ExecutionStore.listStaleCalls`，产出分流结果；验证：终态调用不出现在结果里。

## 2. 断点续跑

- [x] 2.1 新增 `spi.execution.recovery.ResumePlan`：从最新检查点取出计划游标、已完成步骤集合、待处理调用；验证：无检查点时退化为「以成功流水为准」。
- [x] 2.2 `ResumePlan.derive`：把检查点与调用流水合并为「待续步骤列表」（保持计划顺序），已成功的步骤必须被排除；验证：已有成功流水的步骤不出现在待续列表。

## 3. 终态不可逆

- [x] 3.1 `AgentSession.withState` 在终态上拒绝任何迁移；验证：`AgentSessionTest` 覆盖每个终态的所有目标状态。
- [x] 3.2 新增 `spi.execution.recovery.LateArrivalHandler`：迟到事实只留痕、不改结论；验证：迟到回调后会话与调用状态均不变，但审计记录增加。

## 4. 恢复报告

- [x] 4.1 新增 `spi.execution.recovery.RecoveryReport`：续跑项、放弃项及原因、是否完全恢复；验证：部分完成时 `fullyRecovered()` 为假且包含原因。

## 5. 集成与验证

- [x] 5.1 真实 PostgreSQL：超期扫描与迟到回调的端到端验证；验证：`PgRecoveryIntegrationTest` 在 Docker 可用时全部通过（0 跳过）。
- [x] 5.2 内存与数据库实现跑同一组恢复契约断言；验证：两者结果一致。
- [x] 5.3 全量回归：`mvn -B -o clean test`；验证：全部模块 `BUILD SUCCESS`。

## 6. 文档同步

- [x] 6.1 `docs/operations-manual.md`：恢复流程、如何读恢复报告、终态不可逆的含义。
- [x] 6.2 `docs/layers/L04-main-agent-orchestration.md`：恢复能力的归属。
- [x] 6.3 `README.md` 能力清单补充恢复语义。
- [x] 6.4 更新 `openspec/changes/EXECUTION-UNIT-ROADMAP.md`。

## Workflow follow-up

- 推送 GitHub 必须等所有阶段完成并经用户确认。
- 阶段 4 `execution-observability-eval` 依赖本阶段完成。
