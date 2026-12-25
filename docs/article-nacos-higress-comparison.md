# 文章对比完成度清单：Nacos + Higress 企业级 MCP 架构 vs agent-platform

> 对照文章《Nacos + Higress 构建企业级 MCP 架构：不改一行代码，让存量业务安全全面接入 AI》
> 关联变更：`openspec/changes/add-nacos-higress-mcp-registry/`（spec-driven-flow-pro）
> 分支：`feature/nacos-higress-mcp`

状态口径：✅ 已实现（代码+测试）｜ 📄 清单承载（部署样例，网关/注册中心本体非平台职责）｜ ⚠️ 未验证（需真实环境，见 known-limitations）

| # | 文章能力 | 平台落点 | 状态 |
|---|---|---|---|
| 1 | Nacos MCP Registry 控制面：服务器/工具定义、版本、端点登记 | `config.mcp-registry` / `McpRegistryPort`、`HttpMcpRegistryAdapter`（Nacos 3.2.4 管理面 OpenAPI `/v3/admin/ai/mcp`，无厂商 SDK） | ✅ 已对真实 Nacos 3.2.4 联调 |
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
| 13 | 真实 Nacos 3.x / Higress 集群端到端联调 | Nacos 3.2.4 + MySQL 8 本地实服已联调（注册/查找/列表/发现/重注册/注销全链路，见下方证据）；Higress 2.2.8 all-in-one 本地实服已拉起并完成 McpBridge CRD 创建/回读/删除验证（见下方证据），REST→MCP 全链路演练未做 | ⚠️ Nacos ✅ / Higress CRD ✅・全链路见 known-limitations「Nacos / Higress 真实集群」 |

## 验证证据

- 契约测试：`McpRegistryContractTest`（3 tests，含真实 Nacos 3.2.4 报文形态的 HTTP 桩：`POST` 重注册返回 409 `code=20005`、更新走 `PUT ... overrideExisting=true`、注销不存在返回 404 `code=50000`）—— `Tests run: 3, Failures: 0, Errors: 0`（JDK 21，`mvn -pl agent-platform-adapter -am test -Dtest=McpRegistryContractTest`，2026-12-25 复跑通过）。
- 真实环境联调：独立验证程序 `LiveVerify`（仓库外 `D:\myproject\nacos-verify-32\`）对真实 **Nacos 3.2.4**（standalone + MySQL 8.0，`http://127.0.0.1:8848/nacos`）走完 注册 → 按名+版本查找 → 列表 → 工具发现（`discoverTools` 自服务器详情 `toolSpec` 展开）→ 重注册幂等更新 → 注销 全链路并通过。联调中实测并回写适配器的关键报文事实：
  - 管理面是 `/v3/admin/ai/mcp`（`McpAdminController`），字段 `serverSpecification` / `toolSpecification` / `endpointSpecification` 均为 JSON 字符串；协议 `mcp-streamable`、端点类型 `REF`、`capabilities=["TOOL"]`、工具参数转 `inputSchema`，平台专有字段保留在 `toolSpec.extensions`。
  - 同名同版本再次 `POST` 返回 HTTP 409（`code=20005` 资源冲突），适配器捕获后改走 `PUT` + `overrideExisting=true`，并保留首次 `registeredAt`，保证重注册幂等语义。
  - 9080 端口的 `/v0/servers` 只暴露官方 MCP 注册协议、不含完整工具 Schema，完整定义在管理面详情中，故 `discoverTools()` 从服务器详情展开工具目录。
  - Nacos 3.2.4 在 JDK 21 上需 `--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED`（JRaft 访问 `ArrayList.elementData`），MySQL JDBC 需 `allowPublicKeyRetrieval=true` 且 `socketTimeout` 放宽到 60000。
- Higress 真实联调（2026-12-25）：本地镜像 `higress/all-in-one:latest` 经 jar 内 `higress-console.build.version=2.2.8` 核实为 2.2.8，已重打标签 `all-in-one:2.2.8`（与 `latest` 同一镜像 ID `f4c603296c4e`，仅别名不占双份空间，双标签图示非两个容器）。容器 `higress-verify` 启动后控制台 8001 返回 200；内嵌 apiserver（`https://127.0.0.1:18443`）上实测 `McpBridge`（`networking.higress.io/v1`）创建 → 回读 → 删除：提交 `spec.registries[{type:nacos3,name:nacos-verify,domain:127.0.0.1:8848,port:8848}]` 成功建为 `verify-bridge`，回读字段一致，删除成功。注意真实 CRD 只有 `spec.registries[]`（type/name/domain/port），本文档 `deploy/higress/mcp-bridge.yaml` 是平台侧映射样例而非可直接 apply 的 CR，REST→MCP 工具生成走控制台/`/app/tools/mcp/openapiToMcpserver.sh`，未在本轮做存量 REST 全链路演练。
- 镜像存储：Docker Desktop 数据盘在 F 盘（`settings-store.json` 中 `DataFolder=F:\DockerData`，`F:\DockerData\wsl\disk\docker_data.vhdx` 约 30.9GB）；C 盘 `%LOCALAPPDATA%\Docker\wsl\main\ext4.vhdx` 仅 0.16GB 壳文件，后续拉取自动进 F 盘。
- 三表一致性：`PortIdentifierConsistencyTest`、`PortImplementationCatalogTest`、`ContractVerificationCatalogTest`（全量 `mvn test` 时一并通过）。
- SPI 纯度：无 `com.alibaba.nacos:*` 依赖（ADR-0006 Enforcer）。

## 未完成项（checklist，逐项跟踪）

- [x] 在真实 Nacos 3.2.4 环境联调管理面 OpenAPI 报文（信封、字段名、错误码：409/`20005`、404/`50000`），差异已回写 `HttpMcpRegistryAdapter` 与契约测试桩。
- [x] 在目标 Higress 2.2.8 版本核对 McpBridge CRD 字段（2026-12-25 本地 all-in-one 实服验证：`networking.higress.io/v1`、`spec.registries[].type/name/domain/port`，创建/回读/删除通过）。注：`deploy/higress/mcp-bridge.yaml` 仍是平台侧映射样例、非可直接 apply 的 CR（REST→MCP 工具生成走 Higress 控制台的 OpenAPI 转换），流控 CRD 字段未在本轮核对。
- [ ] 存量 REST 服务真实接入演练（桥接→目录登记→Agent 调用→限流/熔断/HITL 全链路）。
