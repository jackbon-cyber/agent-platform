# Design

## Context

- 既有 `config.registry`（`AiRegistryPort`）管理服务实例（心跳/健康/版本指针），`orchestration.mcp`（`McpToolInvokerPort`）负责工具调用。三者分工：实例寻址、工具调用、工具目录——目录此前无端口承载。
- ADR-0006：Enforcer 禁止 `com.alibaba.nacos:*` 进入平台依赖面；厂商能力只能以 HTTP OpenAPI 出现在 adapter 层。
- 三表一致性是既有硬约束：SPI `PORT_ID` ↔ `PortImplementationIds.byPort()` ↔ `PortImplementationCatalog`/`ContractVerificationCatalog`，由 `PortIdentifierConsistencyTest` 双向守护。

## Decisions

### 决策 1：新建端口 `config.mcp-registry`，不复用 `AiRegistryPort`

**选择**：新增 `McpRegistryPort`，键为 `(serverName, version)`，值含端点、命名空间、工具清单（参数 Schema）、元数据、注册/更新时刻。

**理由**：实例注册表回答「哪个进程在跑这些」，MCP 目录回答「哪些 AI 能力以哪个版本对外」。复用会让心跳过期清理与工具版本下线互相干扰，且 `AiRegistryPort` 无处承载 JSON Schema。

**放弃**：在 `AiRegistryPort` 上加工具方法——接口膨胀且两个端口的降级语义不同（实例降级可接受不一致，目录降级必须显式声明）。

### 决策 2：生产实现走 HTTP OpenAPI，不引 Nacos SDK

**选择**：`HttpMcpRegistryAdapter` 以 JDK `HttpClient` 调用 `{base}/mcp/servers` 系列端点，Jackson 仅作私有字段；`/mcp/tools` 返回 404 时由服务器清单本地展开。

**理由**：ADR-0006 硬约束；且与既有 `HttpRegistryAdapter` 同一口径——换注册中心只换基址与报文格式，契约与调用方不变。

### 决策 3：Schema 合法性在契约层校验

**选择**：`McpServerRegistration` 构造时校验每个工具 `parameters` 为 `type=object` 且含 `properties` 映射的 JSON Schema。

**理由**：参数定义非法意味着 Agent 会拿错误 Schema 组织调用，错误若等到执行期才暴露已晚（可能已产生副作用）；契约层拒绝使失败前移，且平台/注册中心对「合法」只有一个口径。

### 决策 4：降级实现显式声明 `degraded=true`

**选择**：`LocalMcpRegistryAdapter` 进程内登记并如实声明降级；生产实现声明 `degraded=false`。

**理由**：与既有实例注册表降级同一取舍——多实例下各进程目录可能不一致，降级因此不静默，装配快照可据此记录降级事实。

### 决策 5：Higress 数据面只交付部署清单，不进 SPI

**选择**：`deploy/higress/` 交付 McpBridge REST→MCP 映射模板、双路径域名路由、五级流控（tenant/agent/user/server/tool）、八维安全样例（身份分离、RBAC/ABAC、多租户、凭据管理、SSRF 防护、数据脱敏、L1–L5 执行门禁+HITL、提示注入防御）。

**理由**：网关是外部组件（L01 已声明本层无端口）；把网关语义写进 SPI 会让换网关变成改契约。平台只对控制面（目录）负责。

## Risks

- Nacos 3.x MCP Registry 的 `/mcp/servers` 报文细节可能与本桩协议有差异——适配器对信封（`{data}`）、404 回退、数组展开做了防御式解析，真实集群联调需在有 Nacos 环境时按 `known-limitations.md` 复核。
- Higress CRD 版本差异：清单为样例口径，上线前须按目标 Higress 版本核对字段。

## Testing

- 契约测试 `McpRegistryContract`（10 组断言）同一组断言跑遍本地与 HTTP 两实现；HTTP 实现走真实往返桩服务端。
- 三表一致性由 `PortIdentifierConsistencyTest`、`PortImplementationCatalogTest`、`ContractVerificationCatalogTest` 守护。
