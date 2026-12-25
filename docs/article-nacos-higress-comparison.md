# 文章对比完成度清单：Nacos + Higress 企业级 MCP 架构 vs agent-platform

> 对照文章《Nacos + Higress 构建企业级 MCP 架构：不改一行代码，让存量业务安全全面接入 AI》
> 关联变更：`openspec/changes/add-nacos-higress-mcp-registry/`（spec-driven-flow-pro）
> 分支：`feature/nacos-higress-mcp`

状态口径：✅ 已实现（代码+测试）｜ 📄 清单承载（部署样例，网关/注册中心本体非平台职责）｜ ⚠️ 未验证（需真实环境，见 known-limitations）

| # | 文章能力 | 平台落点 | 状态 |
|---|---|---|---|
| 1 | Nacos MCP Registry 控制面：服务器/工具定义、版本、端点登记 | `config.mcp-registry` / `McpRegistryPort`、`HttpMcpRegistryAdapter`（HTTP OpenAPI `/mcp/servers`） | ✅ |
| 2 | 工具参数 JSON Schema 校验 | `McpServerRegistration` 契约层校验 `type=object`+`properties`；`McpRegistryContract.invalidToolSchemaIsRejectedAtContractLayer` | ✅ |
| 3 | 工具目录发现（tools/list 注册侧来源） | `discoverTools()`、命名空间前缀 `qualifiedName`；`/mcp/tools` 404 时本地展开回退 | ✅ |
| 4 | 幂等注册/注销、保留首次注册时刻 | SPI 契约 + 两实现 + 契约测试 `registrationIsIdempotentAndPreservesFirstRegisteredAt`、`deregistrationIsIdempotent` | ✅ |
| 5 | 降级不静默 | `LocalMcpRegistryAdapter degraded=true` / HTTP `false`，契约 `degradationStateIsDeclared` | ✅ |
| 6 | 不改代码接入：存量 REST → MCP 桥接 | `deploy/higress/mcp-bridge.yaml` McpBridge 映射模板（方法/路径/参数→工具） | 📄 |
| 7 | 双路径域名路由（MCP 面 vs 存量 REST 面） | `deploy/higress/mcp-bridge.yaml` routing.domains/rules | 📄 |
| 8 | 消费者认证 + 三身份分离（消费者/Agent/工具） | `deploy/higress` security.identities；平台侧 `Security`/`ThreatScannerPort` 既有能力 | 📄 |
| 9 | 八维安全：RBAC/ABAC、多租户、凭据管理、抗 SSRF、数据脱敏 | `deploy/higress` security.* 样例；凭据走外部密钥管理 | 📄 |
| 10 | L1–L5 执行门禁 + HITL（高风险工具人工确认） | `deploy/higress` executionGating；平台侧执行单元审批（`approval`）既有能力 | 📄 |
| 11 | 提示注入/工具投毒防御 | `deploy/higress` threatDefense；平台侧 `security.threat` 端口契约测试既有 | 📄 |
| 12 | 五级流控：租户/Agent/用户/服务/工具限流 + 熔断 + 重试幂等键 | `deploy/higress` trafficGovernance；重试须带稳定 `Idempotency-Key`（对齐 `ToolCallRecord.idempotencyKey`） | 📄 |
| 13 | 真实 Nacos 3.x / Higress 集群端到端联调 | 本地以真实 HTTP 往返桩服务端验证协议形态；真实集群报文/CRD 版本差异未验证 | ⚠️ 见 known-limitations「Nacos/Higress 真实集群」 |

## 验证证据

- 契约测试：`McpRegistryContractTest` + `RegistryContractTest` —— `Tests run: 6, Failures: 0, Errors: 0`（本地+HTTP 同组断言，真实 HTTP 往返）。
- 三表一致性：`PortIdentifierConsistencyTest`、`PortImplementationCatalogTest`、`ContractVerificationCatalogTest`（全量 `mvn test` 时一并通过）。
- SPI 纯度：无 `com.alibaba.nacos:*` 依赖（ADR-0006 Enforcer）。

## 未完成项（checklist，逐项跟踪）

- [ ] 在真实 Nacos 3.x 环境联调 `/mcp/servers` 报文（信封、字段名、错误码），与桩协议差异回写 `HttpMcpRegistryAdapter`。
- [ ] 在目标 Higress 版本核对 McpBridge/流控 CRD 字段后，将 `deploy/higress/mcp-bridge.yaml` 样例转为可 apply 清单。
- [ ] 存量 REST 服务真实接入演练（桥接→目录登记→Agent 调用→限流/熔断/HITL 全链路）。
