# Tasks

## 1. 隐私保护（先做，因为它是约束而不是功能）

- [x] 1.1 新增 `spi.observability.RedactionPolicy`：默认脱敏、显式才记录原文、敏感字段遮蔽；验证：默认路径下原文不出现在结果里，显式开启后出现且被标记。
- [x] 1.2 敏感字段识别（密钥、令牌、密码、邮箱、手机号等）常量化；验证：含敏感字段的 JSON 入参被逐项遮蔽，非敏感字段保留。
- [x] 1.3 长文本压缩：保留首尾 + 稳定哈希；验证：两条不同文本的哈希不同，同一文本哈希稳定，且不可还原为原文。

## 2. 追踪跨度

- [x] 2.1 新增 `spi.observability.ExecutionSpan`：步骤、工具、父子、开始/结束、状态、提示词版本标识（不含原文）；验证：非法区间（结束早于开始）被拒绝。
- [x] 2.2 新增 `spi.observability.ExecutionTrace`：聚合多个跨度，提供总耗时与最慢步骤；验证：三步追踪能定位最慢一步。
- [x] 2.3 提示词版本以<b>标识</b>记录而不是内容；验证：跨度中不含提示词原文。

## 3. 执行度量

- [x] 3.1 新增 `spi.observability.ExecutionMetrics`：按状态计数（成功/失败/未知/超时分别独立）、重试次数、发件箱积压；验证：未知与超时不被计入失败。
- [x] 3.2 耗时分位：中位数与 p95；验证：空样本返回明确结果而不是除零异常，单样本分位正确。

## 4. 评估

- [x] 4.1 新增 `spi.observability.EvalSample`：输入、期望、实际、失败原因、来源执行标识；验证：必填校验。
- [x] 4.2 新增 `spi.observability.EvalReport`：样本数、通过数、失败原因汇总、结论；验证：空样本结论为「无样本」而不是通过。
- [x] 4.3 `EvalReport.score`：对样本集打分产出报告；验证：部分失败时结论为失败且列出原因。

## 5. 验证与文档

- [x] 5.1 全量回归：`mvn -B -o clean test`；验证：全部模块 `BUILD SUCCESS`。
- [x] 5.2 `docs/operations-manual.md`：如何看追踪、如何解读度量、如何开启原文记录（及其风险）。
- [x] 5.3 `docs/layers/L17-observability.md`（若存在）与 `README.md` 能力清单同步。
- [x] 5.4 更新 `openspec/changes/EXECUTION-UNIT-ROADMAP.md`。

## Workflow follow-up

- 推送 GitHub 必须等所有阶段完成并经用户确认。
- 阶段 5 `execution-guardrails-hitl` 依赖本阶段完成。
