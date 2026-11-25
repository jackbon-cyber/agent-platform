# 17 层逐层讲解

每一篇包含三部分：**这一层解决什么问题** / **职责边界** / **企业如何改动这一层 + 常见坑**。

第 1、3、8 层是**外部组件/外部能力**，文档中标注为「适配说明」—— 平台做的是接入，不是自建。

| 层 | 名称 | 端口 | 文档 |
|---|---|---|---|
| 1 | 流量网关层 | `TrafficGatewayPort` | [L01-traffic-gateway.md](L01-traffic-gateway.md) |
| 2 | Agent API 网关层 | `AgentSessionPort` | [L02-agent-api-gateway.md](L02-agent-api-gateway.md) |
| 3 | 消息队列层 | `MessageBusPort` | [L03-message-bus.md](L03-message-bus.md) |
| 4 | 主 Agent 业务逻辑层 | `IntentResolverPort` | [L04-main-agent-orchestration.md](L04-main-agent-orchestration.md) |
| 5 | 子 Agent 业务逻辑层 | `SubAgentExecutorPort` | [L05-sub-agent.md](L05-sub-agent.md) |
| 6 | Skills 层 | `SkillExecutionPort` | [L06-skills.md](L06-skills.md) |
| 7 | AI 网关层 | `ModelProviderPort` | [L07-ai-gateway.md](L07-ai-gateway.md) |
| 8 | 模型层 | `ModelProviderPort`（第 7 层调用） | [L08-model.md](L08-model.md) |
| 9 | MCP 网关层 | `McpToolInvokerPort` | [L09-mcp-gateway.md](L09-mcp-gateway.md) |
| 10 | 知识库层 | `KnowledgeRetrieverPort` / `KnowledgeIndexerPort` | [L10-knowledge-base.md](L10-knowledge-base.md) |
| 11 | 记忆系统层 | `SemanticMemoryStorePort` / `EpisodicStorePort` | [L11-memory-system.md](L11-memory-system.md) |
| 12 | AI 配置中心 | `AiConfigSourcePort` | [L12-ai-config-center.md](L12-ai-config-center.md) |
| 13 | AI 注册中心 | `AiRegistryPort` | [L13-ai-registry.md](L13-ai-registry.md) |
| 14 | AI 评估体系 | `EvalDatasetPort` / `EvalJudgePort` | [L14-ai-evaluation.md](L14-ai-evaluation.md) |
| 15 | AI 安全体系 | `ThreatScannerPort` | [L15-ai-security.md](L15-ai-security.md) |
| 16 | AI 治理体系 | `AuditSinkPort` | [L16-ai-governance.md](L16-ai-governance.md) |
| 17 | AI 弹性伸缩体系 | `MetricsSourcePort` | [L17-elastic.md](L17-elastic.md) |

## 怎么读这些文档

**第一次接触平台** —— 按顺序读 1 → 17，每篇约 5 分钟，能建立完整心智模型。

**要接自己的技术栈** —— 直接跳到对应层，看「企业如何改动这一层」那一节。

**要排查线上问题** —— 重点看每篇的「常见坑」，那些是实际踩过的。

**要给团队做培训** —— 用 [仓库根 README](../../README.md) 的组织方式：概念主线用 1-6 + 12-13，落地主线用 7-11 + 14-17。

## 三条课程主线的分层映射

| 主线 | 覆盖层 | 目标 |
|---|---|---|
| **架构破局** | 1、2、4、5、9、13 | 建立分层职责与可插拔边界的认知 |
| **智体跃迁** | 4、5、6、7、8、14 | 从单次问答到可评估的智能体 |
| **知识筑基** | 10、11、12、15、16、17 | 知识、记忆与治理的落地方法论 |

## 贯穿所有层的四条铁律

1. **端口在 `spi`，实现在 `adapter`，路由在 `core`** —— 依赖方向由构建期强制
2. **降级必须显式可见** —— 静默降级比直接失败更危险
3. **能力必须如实声明** —— 装配期判定兼容性，运行期才发现代价太高
4. **配置驱动选择，禁止 `if` 分支堆砌** —— 加一种实现不应让任何调度方法被修改

这四条铁律的决策依据见 [ADR 目录](../adr/)。
