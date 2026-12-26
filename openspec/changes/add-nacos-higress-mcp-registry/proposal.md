# Proposal

## Why

企业级 MCP 架构落地时，存量 REST 服务接入 AI 面临两个平台级缺口：

1. **工具目录无处安放**：MCP 工具定义（工具清单、参数 JSON Schema、版本、端点）需要一个控制面登记与发现；现有 `config.registry`（`AiRegistryPort`）管理的是服务实例（注册/心跳/发现），键为「服务名+实例标识」，而 MCP 目录的键为「服务器名+版本」——两者是「运行时寻址」与「AI 能力目录」两种不同事实，混用会让注销实例与下线工具混为一谈。
2. **数据面治理无处落地**：存量 REST → MCP 的协议转换、消费者认证、八维安全、五级流控需要 Higress 数据面承载；平台侧需要的是部署清单与配置口径，而不是在业务代码里手写网关逻辑。

本变更在 `agent-platform` 现有工程内新增 MCP 注册中心端口（控制面）与 Higress/Nacos 部署清单（数据面），不新建独立工程、不引入厂商 SDK（ADR-0006）。

## What Changes

- 新增 SPI 契约 `spi.config.McpRegistryPort`（`config.mcp-registry`）：注册/更新、幂等注销、按名+版本查找、清单列举、工具目录发现；工具参数 Schema 在契约层校验（`type=object` 且含 `properties` 映射）。
- 新增生产实现 `adapter.config.http.HttpMcpRegistryAdapter`：走 Nacos MCP Registry HTTP OpenAPI（`/mcp/servers`、`/mcp/tools`），标准 `HttpClient` + Jackson，`degraded=false`。
- 新增降级实现 `adapter.config.local.LocalMcpRegistryAdapter`：进程内登记，`degraded=true`，Nacos 不可用时工具发现仍可完成。
- 三表登记：`spec.PortImplementationIds`（38 个实现标识）、`core.PortImplementationCatalog`（描述/工厂/必需参数）、`ContractVerificationCatalog` + `PortIdentifierConsistencyTest.SPI_PORT_IDS`。
- 新增可复用契约套件 `McpRegistryContract` 与运行器 `McpRegistryContractTest`（真实 HTTP 往返桩服务端）。
- 新增部署清单 `deploy/nacos/` 与 `deploy/higress/`：Nacos MCP Registry 服务端点配置、Higress McpBridge REST→MCP 映射模板、双路径域名路由、五级流控与八维安全策略样例。
- 同步文档：`docs/layers/L09-mcp-gateway.md`、`docs/layers/L13-ai-registry.md`、`docs/known-limitations.md`，并产出文章对比完成度清单。

## Capabilities

### New Capabilities

- `config/mcp-registry`：MCP 服务器/工具定义的控制面登记与发现契约，含幂等、版本、Schema 校验与降级声明。

### Modified Capabilities

（无：不修改既有能力规格。`config.registry` 保持实例注册语义不变；Higress 数据面为部署侧清单，不进入 SPI 契约。）

## Impact

**受影响的既有代码**

| 类 / 接口 | 影响 |
|---|---|
| `spec.PortImplementationIds` | 新增 2 个实现标识（38 个总数）与 `config.mcp-registry` 条目，向后兼容（仅新增） |
| `core.port.PortImplementationCatalog` | 新增描述/工厂/必需参数 `base-uri`，向后兼容 |
| `ContractVerificationCatalog` / `PortIdentifierConsistencyTest` | 新增端口登记，向后兼容 |
| `starter.PortAssemblyAutoConfiguration` | 文档注释中实现总数 36 → 38 |

**向后兼容性**：全部为新增端口与新增实现，既有端口、配置键、HTTP 接口不变；旧部署不选 `config.mcp-registry` 即完全不受影响。

**新增依赖**：无新增 Maven 依赖（Jackson 已由 adapter 层显式声明并经父 BOM 管理）。禁止引入 `com.alibaba.nacos:*`（ADR-0006 Enforcer）。

**非目标**：不实现 Higress 网关本体、不实现 Nacos 服务端本体、不改 `orchestration.mcp` 调用路径；八维安全与五级流控以部署清单样例承载，真实集群验证见 `known-limitations.md`。
