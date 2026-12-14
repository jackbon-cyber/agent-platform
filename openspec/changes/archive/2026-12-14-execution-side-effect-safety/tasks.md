# Tasks

## 1. 幂等调用边界

- [x] 1.1 新增 `spi.execution.ToolInvocation`（工具标识、步骤标识、入参、期限）与 `spi.execution.ToolInvoker`（真实调用函数式接口），使装饰器不依赖具体工具实现；验证：`ToolInvocationTest` 覆盖必填校验。
- [x] 1.2 新增 `spi.execution.IdempotentInvocation` 领域服务：以幂等键为界「先取既有记录，没有才建并放行真实调用」；验证：同一逻辑步骤连续两次调用，外部调用计数为 1，且第二次返回同一流水标识。
- [x] 1.3 并发安全：建流水命中唯一约束时取回既有记录而不是报错；验证：多线程同时提交同一步骤，外部调用计数恰为 1，流水恰为 1 条。

## 2. 未知结果与有界重试

- [x] 2.1 新增 `spi.execution.RetryPolicy`（最大次数、退避上限）与判定：只有 `FAILED` 允许自动重放，`TIMEOUT`/`UNKNOWN` 一律不允许；验证：单元测试逐项断言各状态的可重放性。
- [x] 2.2 新增 `spi.execution.ToolCallProbe`（查证入口）与 `spi.execution.ToolCallResolution`（已发生 / 未发生 / 无法查证）；验证：`ToolCallResolutionTest` 覆盖三态。
- [x] 2.3 新增 `spi.execution.UnknownCallResolver`：把 `UNKNOWN` 调用按三态处置（记成功、允许新尝试、转人工）；验证：无法查证时不得发起新尝试。

## 3. 发件箱

- [x] 3.1 新增 `spi.execution.OutboxEvent`（事件标识、聚合类型/标识、事件类型、载荷、状态、尝试次数）与 `spi.execution.store.OutboxStore`（追加、取待发送、标记已发送/失败）；验证：`OutboxEventTest` 覆盖必填与状态。
- [x] 3.2 新增 `spi.execution.OutboxDispatcher`：取待发送 → 推送 → 标记；推送失败保留待发送并计次；验证：投递成功后不再被取出，失败后仍在待发送集合且尝试次数递增。
- [x] 3.3 迁移脚本 `V5__agent_platform_side_effect_safety.sql`：状态收紧为 PENDING/SENT、发送时刻一致性约束、投递与未知态索引；验证：真实 PostgreSQL 上执行成功，索引存在。

## 4. 乐观锁重试

- [x] 4.1 新增 `spi.execution.OptimisticRetry`：冲突后重新加载并重新判定，有最大次数；验证：冲突两次后成功；达到上限后抛出且不覆盖并发方修改。

## 5. 集成与验证

- [x] 5.1 把装饰器与发件箱接入执行单元端口（仅新增方法，旧方法不变）；验证：`PlatformServerPortWiringTest` 与装配测试通过。
- [x] 5.2 契约测试扩展：并发重复登记、未知不可重放、发件箱不丢不重；验证：内存实现与真实 PostgreSQL 实现跑同一组断言全部通过（0 跳过，Docker 可用时）。
- [x] 5.3 全量回归：`mvn -B -o clean test`；验证：全部模块 `BUILD SUCCESS`。

## 6. 文档同步（能力新增必须同步）

- [x] 6.1 `README.md`：执行单元新增「副作用安全」能力说明。
- [x] 6.2 `docs/layers/L04-main-agent-orchestration.md`：幂等边界与发件箱的归属说明。
- [x] 6.3 `docs/operations-manual.md`：如何处置 `UNKNOWN` 调用、如何查看发件箱积压、如何重试。
- [x] 6.4 `docs/secondary-development.md`：如何为自有工具接入幂等边界。
- [x] 6.5 更新 `openspec/changes/EXECUTION-UNIT-ROADMAP.md` 的阶段状态。

## Workflow follow-up

- 推送 GitHub 必须等所有阶段完成并经用户确认。
- 阶段 3 `execution-recovery` 依赖本阶段完成。
