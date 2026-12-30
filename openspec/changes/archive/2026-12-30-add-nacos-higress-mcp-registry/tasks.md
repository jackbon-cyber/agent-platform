# Tasks

## 1. SPI 契约与三表登记

- [x] 1.1 新增 `spi.config.McpRegistryPort`（`config.mcp-registry`）：注册/更新、幂等注销、查找、列举、工具发现，`McpServerRegistration` 在构造期校验工具参数 Schema（`type=object` 且含 `properties`）；验证：契约层单测断言非法 Schema 被拒绝。
- [x] 1.2 在 `spec.PortImplementationIds` 登记 `config.mcp-registry.http` / `.local` 并写入 `byPort`（总数 38）；验证：`PortIdentifierConsistencyTest` 通过。
- [x] 1.3 在 `core.PortImplementationCatalog` 登记描述、工厂与必需参数 `base-uri`，在 `ContractVerificationCatalog` 登记已验证实现；验证：`PortImplementationCatalogTest`、`ContractVerificationCatalogTest` 通过。

## 2. 适配器实现

- [x] 2.1 新增降级实现 `LocalMcpRegistryAdapter`（`degraded=true`，保留首次注册时刻）；验证：`McpRegistryContractTest` 本地实现全组通过。
- [x] 2.2 新增生产实现 `HttpMcpRegistryAdapter`（Nacos HTTP OpenAPI，404 回退本地展开，`degraded=false`）；验证：真实 HTTP 往返桩服务端全组通过。

## 3. 部署清单（数据面）

- [x] 3.1 `deploy/nacos/`：McpRegistry 服务端点与命名空间配置样例；验证：文件存在且键名与适配器协议路径一致。
- [x] 3.2 `deploy/higress/`：McpBridge REST→MCP 映射模板、双路径域名路由、五级流控与八维安全策略样例；验证：每项策略标注对应文章章节。

## 4. 文档同步与文章对比

- [x] 4.1 同步 `docs/layers/L09-mcp-gateway.md`（工具目录归属）与 `docs/layers/L13-ai-registry.md`（新增 MCP 目录端口说明）；验证：文档中的端口标识与 `PortImplementationIds` 一致。
- [x] 4.2 更新 `docs/known-limitations.md`：真实 Nacos/Higress 集群未验证项单独立项；验证：限制条目与本文档对应。
- [x] 4.3 产出文章对比完成度清单 `docs/article-nacos-higress-comparison.md`：逐项标注已实现/清单承载/未验证；验证：清单覆盖文章全部能力章节。

## 5. 验证与推送

- [x] 5.1 全量回归 `mvn test`（spi/spec/adapter/core 门禁全绿）；验证：`BUILD SUCCESS` 且契约测试 0 失败。
- [x] 5.2 `openspec validate add-nacos-higress-mcp-registry` 零错误；验证：退出码 0。
- [x] 5.3 推送 `feature/nacos-higress-mcp` 到 GitHub（`origin`）；验证：远端分支存在且与本地 HEAD 一致。
