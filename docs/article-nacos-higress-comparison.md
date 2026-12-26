# 文章对比完成度清单：Nacos + Higress 企业级 MCP 架构 vs agent-platform

> 对照文章《Nacos + Higress 构建企业级 MCP 架构：不改一行代码，让存量业务安全全面接入 AI》
> 关联变更：`openspec/changes/add-nacos-higress-mcp-registry/`（spec-driven-flow-pro）
> 分支：`feature/nacos-higress-mcp`

状态口径：✅ 已实现（代码+测试）/已实服验证 ｜ 📄 清单承载（部署样例，网关/注册中心本体非平台职责）｜ ⚠️ 未验证（需真实环境，见 known-limitations）

| # | 文章能力 | 平台落点 | 状态 |
|---|---|---|---|
| 1 | Nacos MCP Registry 控制面：服务器/工具定义、版本、端点登记 | `config.mcp-registry` / `McpRegistryPort`、`HttpMcpRegistryAdapter`（Nacos 3.2.4 管理面 OpenAPI `/v3/admin/ai/mcp`，无厂商 SDK） | ✅ 已对真实 Nacos 3.2.4 联调 |
| 2 | 工具参数 JSON Schema 校验 | `McpServerRegistration` 契约层校验 `type=object`+`properties`；`McpRegistryContract.invalidToolSchemaIsRejectedAtContractLayer` | ✅ |
| 3 | 工具目录发现（tools/list 注册侧来源） | `discoverTools()`、命名空间前缀 `qualifiedName`；`/mcp/tools` 404 时本地展开回退 | ✅ |
| 4 | 幂等注册/注销、保留首次注册时刻 | SPI 契约 + 两实现 + 契约测试 `registrationIsIdempotentAndPreservesFirstRegisteredAt`、`deregistrationIsIdempotent` | ✅ |
| 5 | 降级不静默 | `LocalMcpRegistryAdapter degraded=true` / HTTP `false`，契约 `degradationStateIsDeclared` | ✅ |
| 6 | 不改代码接入：存量 REST → MCP 桥接 | `deploy/higress/mcp-bridge.yaml` McpBridge 映射模板（方法/路径/参数→工具）；实服资产 `deploy/higress/verify/`（最小 REST 订单服务 + OpenAPI 3.0.3 + 官方 `openapiToMcpserver.sh` 生成工具） | ✅ 已实服全链路验证 |
| 7 | 双路径域名路由（MCP 面 vs 存量 REST 面） | `deploy/higress/mcp-bridge.yaml` routing.domains/rules | 📄 |
| 8 | 消费者认证 + 三身份分离（消费者/Agent/工具） | `deploy/higress` security.identities；平台侧 `Security`/`ThreatScannerPort` 既有能力；实服 `key-auth` WasmPlugin 生效验证（401 拒绝无 key/错误 key，带 key 通过） | ✅ 认证插件实服生效 / 📄 三身份样例 |
| 9 | 八维安全：RBAC/ABAC、多租户、凭据管理、抗 SSRF、数据脱敏 | `deploy/higress` security.* 样例；凭据走外部密钥管理；实服 `request-block` WasmPlugin 生效验证（403 阻断） | ✅ 拦截插件实服生效 / 📄 其余样例 |
| 10 | L1–L5 执行门禁 + HITL（高风险工具人工确认） | `deploy/higress` executionGating；平台侧执行单元审批（`approval`）既有能力 | 📄 |
| 11 | 提示注入/工具投毒防御 | `deploy/higress` threatDefense；平台侧 `security.threat` 端口契约测试既有 | 📄 |
| 12 | 五级流控：租户/Agent/用户/服务/工具限流 + 熔断 + 重试幂等键 | `deploy/higress` trafficGovernance；重试须带稳定 `Idempotency-Key`（对齐 `ToolCallRecord.idempotencyKey`） | 📄 |
| 13 | 真实 Nacos 3.x / Higress 集群端到端联调 | Nacos 3.2.4 + MySQL 8 本地实服（注册/查找/列表/发现/重注册/注销全链路）；Higress 2.2.8 all-in-one 实服 McpBridge CRD + OpenAPI→MCP 工具转换 + SSE/Redis 会话 + Agent 工具调用 + key-auth 认证全链路通过（见下方证据与 `deploy/higress/verify/`） | ✅ 实服全链路验证（单节点；流控/HITL 插件级压测见已知限制） |

## 验证证据

- 契约测试：`McpRegistryContractTest`（3 tests，含真实 Nacos 3.2.4 报文形态的 HTTP 桩：`POST` 重注册返回 409 `code=20005`、更新走 `PUT ... overrideExisting=true`、注销不存在返回 404 `code=50000`）—— `Tests run: 3, Failures: 0, Errors: 0`（JDK 21，`mvn -pl agent-platform-adapter -am test -Dtest=McpRegistryContractTest -Dsurefire.failIfNoSpecifiedTests=false`，2026-12-26 复跑通过）。
- 全量回归（2026-12-26）：`mvn test -o` 全反应堆 15/15 模块 `BUILD SUCCESS`，汇总 `Tests run: 1804, Failures: 0, Errors: 0, Skipped: 0`（含 `McpRegistryContractTest`、`PortIdentifierConsistencyTest`、`PortImplementationCatalogTest`、`ContractVerificationCatalogTest` 与 E2E 模块）。
- 真实环境联调：独立验证程序 `LiveVerify`（仓库外 `D:\myproject\nacos-verify-32\`）对真实 **Nacos 3.2.4**（standalone + MySQL 8.0，`http://127.0.0.1:8848/nacos`）走完 注册 → 按名+版本查找 → 列表 → 工具发现（`discoverTools` 自服务器详情 `toolSpec` 展开）→ 重注册幂等更新 → 注销 → 注销幂等 全链路并通过（2026-12-26 复跑 `ALL_LIVE_OK`）。2026-12-26 实服复验发现默认 5s 请求超时在 Nacos 管理面冷启动/首写窗口偶发 `HttpTimeoutException`（同次手工 `DELETE` 实测 2.8s），已将 `HttpMcpRegistryAdapter.DEFAULT_REQUEST_TIMEOUT` 调整为 15s 并重跑契约测试与真实端到端，全部通过。联调中实测并回写适配器的关键报文事实：
  - 管理面是 `/v3/admin/ai/mcp`（`McpAdminController`），字段 `serverSpecification` / `toolSpecification` / `endpointSpecification` 均为 JSON 字符串；协议 `mcp-streamable`、端点类型 `REF`、`capabilities=["TOOL"]`、工具参数转 `inputSchema`，平台专有字段保留在 `toolSpec.extensions`。
  - 同名同版本再次 `POST` 返回 HTTP 409（`code=20005` 资源冲突），适配器捕获后改走 `PUT` + `overrideExisting=true`，并保留首次 `registeredAt`，保证重注册幂等语义。
  - 9080 端口的 `/v0/servers` 只暴露官方 MCP 注册协议、不含完整工具 Schema，完整定义在管理面详情中，故 `discoverTools()` 从服务器详情展开工具目录。
  - Nacos 3.2.4 在 JDK 21 上需 `--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED`（JRaft 访问 `ArrayList.elementData`），MySQL JDBC 需 `allowPublicKeyRetrieval=true` 且 `socketTimeout` 放宽到 60000。
- Higress 真实联调（2026-12-25 首验，2026-12-26 重启后复验）：本地镜像 `higress/all-in-one:latest` 经 jar 内 `higress-console.build.version=2.2.8` 核实为 2.2.8，已重打标签 `all-in-one:2.2.8`（与 `latest` 同一镜像 ID `f4c603296c4e`，仅别名不占双份空间，双标签图示非两个容器）。容器 `higress-verify` 启动后内嵌 apiserver（`https://127.0.0.1:18443`）上实测 `McpBridge`（`networking.higress.io/v1`）创建（201）→ 回读（200）→ 列表 → 删除（200）→ 删后回读（404）全通过；2026-12-26 容器重启后再次完整复验通过（`verify-bridge2`，`spec.registries[0]={type:nacos3,name:nacos-verify,domain:127.0.0.1,port:8848}`）。注意重启后 8001 控制台可能未及时监听（console jar 进程在但端口未起），apiserver/CRD 能力不受影响；真实 CRD 只有 `spec.registries[]`（type/name/domain/port），本文档 `deploy/higress/mcp-bridge.yaml` 是平台侧映射样例而非可直接 apply 的 CR，REST→MCP 工具生成走控制台/`/app/tools/mcp/openapiToMcpserver.sh`，未在本轮做存量 REST 全链路演练。
- Higress 2.2.8 流控/安全插件实查（2026-12-26）：apiserver 暴露 `networking.higress.io/v1`（`mcpbridges`、`http2rpcs`）与 `extensions.higress.io/v1alpha1`（`wasmplugins`）；镜像 `/usr/share/nginx/html/plugins/` 内置 46 类插件，含 `mcp-server`、`ai-token-ratelimit`、`ai-quota`、`ai-security-guard`、`ai-data-masking`、`key-auth`/`jwt-auth`/`hmac-auth`/`oauth`/`oidc`、`request-block`/`waf`、`cluster-key-rate-limit`/`key-rate-limit`、`ext-auth`/`opa`；实服 `WasmPluginList` 中默认内置 `key-auth.internal`（`phase=AUTHN`、`priority=310`、`failStrategy=FAIL_OPEN`、`url=http://localhost:8002/plugins/key-auth/2.0.1/plugin.wasm`）。由此确认文章中的五级流控/鉴权/脱敏/防护在 2.2.8 是通过 `WasmPlugin` + 消费端配置落地，**没有独立的 `rate-limit`/`circuit-breaker` CRD**；`deploy/higress/mcp-bridge.yaml` 的 `trafficGovernance`/`security` 仍是平台侧策略映射样例，若要落到真实 Higress 需映射为对应 WasmPlugin 与路由插件配置（本轮已实服验证 `key-auth`、`request-block` 生效，五级流控压测见 `known-limitations.md`）。
- **存量 REST → Higress MCP → Nacos 3.2.4 → Agent 工具调用全链路实服验证（2026-12-26，`FULL_CHAIN_OK`，资产见 `deploy/higress/verify/`）**：
  - 后端：`minimal-order-service.py` 在 `higress-verify` 容器内 `172.17.0.2:18082` 运行，零 MCP 改造，仅提供 `GET /openapi.json`（3.0.3）、`GET /api/orders/{orderId}`、`POST /api/orders/{orderId}/cancel`。
  - 转换：官方 `/app/tools/mcp/openapiToMcpserver.sh` 将 `order-openapi.json` 转为 `mcp-server-generated.yaml`（工具 `query_order`、`cancel_order`），落为 `mcp-server-order-service.internal` WasmPlugin 2.0.3 的 `matchRules[].config.tools[]`（输出见 `deploy/higress/verify/mcp-server-wasmplugin.yaml`）。
  - 路由/桥接：`McpBridge default` 静态注册项 `order-service` → `172.17.0.2:18082:80`、`nacos3` 注册项 `nacos-verify` → `192.168.10.11:8848`；Ingress `mcp-server-order-service.internal`（前缀 `/mcp-servers/order-service`）注解 `higress.io/destination: order-service.static:80`，与 Envoy cluster `outbound|80||order-service.static` 一致（端口错配会 503）。
  - 会话：`higress-config` ConfigMap `mcpServer.redis.address=172.17.0.3:6379` 指向 `mcp-verify-redis`（`redis:7-alpine`，`PONG`）；`golang-filter-mcp-session` 通过 Redis 保存 `mcp-server-session:v1:48:higress-system/mcp-server-order-service.internal:36:<uuid>` 会话键，SSE GET 建会话、POST RPC 结果经 SSE 回传。
  - 认证：`key-auth.internal` 2.0.0 实服配置 `keys=["x-api-key"]`、`credentials=["demo-secret-key"]`、`global_auth=true`；实测无 key/错 key 返回 401（`response_code_details=via_wasm::higress-system.key-auth.internal::Request_denied_by_Key_Auth_check._Invalid_API_key`），带 `x-api-key` 全链路通过。`request-block` 2.0.0 `block_urls=["/debug/config_dump"]` 实测 403（`request-block.url_blocked.keyword`），测试后已清理，最终基线只保留 `key-auth.internal` 与 `mcp-server-order-service.internal`。
  - 端到端结果：`ENDPOINT /mcp-servers/order-service?sessionId=...` → `initialize 200` → `notifications/initialized 202` → `tools/list 200` → `tools/call query_order 200`（`{"orderId":"1001","status":"PAID","amount":"99.00","owner":"u-1"}`）→ `tools/call cancel_order 200`（`{"ok":true,"orderId":"1002","status":"CANCELLED"}`）→ `NACOS_DETAIL ['query_order','cancel_order'] http://127.0.0.1:18080/mcp-servers/order-service/sse`、`NACOS_LIST total=1`、`NACOS_INSTANCES [('127.0.0.1',18080)]` → `FULL_CHAIN_OK`；网关访问日志确认 `upstream_host=172.17.0.2:18082` 与 `response_code=200`；带 key 复跑同一脚本再次 `FULL_CHAIN_OK`。
- Nacos 2.4.3 兼容基线实服验证（2026-12-26）：`nacos/nacos-server:v2.4.3` + MySQL 8.0（`verify-nacos-old` / `nacos243-mysql`，宿主 `18848`）跑通 `/v1/console/server/state`（2.4.3）、`/actuator/health`、命名空间创建/查询、配置发布/读取/更新/删除与读后 404、服务注册/心跳/权重更新/实例列表/注销、以及容器重启后命名空间/配置/服务名持久化（MySQL 落库确认）。默认嵌入式 Derby 在受限内存下会报 `load derby-schema.sql error` / `Login timeout exceeded`，外部 MySQL 可稳定运行。
- 镜像存储：Docker Desktop 数据盘在 F 盘（`settings-store.json` 中 `DataFolder=F:\DockerData`，`F:\DockerData\wsl\disk\docker_data.vhdx` 约 30.9GB）；C 盘 `%LOCALAPPDATA%\Docker\wsl\main\ext4.vhdx` 仅 0.16GB 壳文件，后续拉取自动进 F 盘。
- 三表一致性：`PortIdentifierConsistencyTest`、`PortImplementationCatalogTest`、`ContractVerificationCatalogTest`（全量 `mvn test` 时一并通过）。
- SPI 纯度：无 `com.alibaba.nacos:*` 依赖（ADR-0006 Enforcer）。

## 未完成项（checklist，逐项跟踪）

- [x] 在真实 Nacos 3.2.4 环境联调管理面 OpenAPI 报文（信封、字段名、错误码：409/`20005`、404/`50000`），差异已回写 `HttpMcpRegistryAdapter` 与契约测试桩。
- [x] 在目标 Higress 2.2.8 版本核对 McpBridge CRD 字段（2026-12-25 首验、2026-12-26 重启后复验：`networking.higress.io/v1`、`spec.registries[].type/name/domain/port`，创建 201/回读 200/列表/删除 200/删后 404 通过）；同步实查流控与鉴权落地形态（`extensions.higress.io/v1alpha1` `WasmPlugin` + 46 类内置插件，无独立限流/熔断 CRD）。注：`deploy/higress/mcp-bridge.yaml` 仍是平台侧映射样例、非可直接 apply 的 CR（REST→MCP 工具生成走 Higress 控制台的 OpenAPI 转换），插件级生效压测未做。
- [x] 存量 REST 服务真实接入演练（桥接→目录登记→Agent 调用）：2026-12-26 完成，`minimal-order-service.py` 零改造经 OpenAPI 3.0.3 → Higress 2.2.8 `mcp-server` WasmPlugin + Redis 会话 → Nacos 3.2.4 目录登记 → `initialize`/`tools/list`/`tools/call`（`query_order` PAID 99.00、`cancel_order` CANCELLED）全链路通过（`FULL_CHAIN_OK`，资产见 `deploy/higress/verify/`）；`key-auth`、`request-block` 插件级拒绝生效已实服验证。
- [ ] 五级流控（租户/Agent/用户/服务/工具限流 + 熔断 + 重试幂等键）与 HITL（高风险工具人工确认）在真实 Higress 上的插件级生效压测：需补齐对应 WasmPlugin（`ai-token-ratelimit`/`ai-quota`/`ext-auth`/`opa`）与审批回调配置，详见 `known-limitations.md` 第九节。
