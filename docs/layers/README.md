# 17 层逐层讲解

每一篇包含三部分：**这一层解决什么问题** / **职责边界** / **企业如何改动这一层 + 常见坑**。

第 1、3、8 层是**外部组件/外部能力**，文档中标注为「适配说明」—— 平台做的是接入，不是自建。

| 层 | 名称 | 端口 | 文档 |
|---|---|---|---|
| 1 | 流量网关层 | —（非端口，流量入口） | [L01-traffic-gateway.md](L01-traffic-gateway.md) |
| 2 | Agent API 网关层 | —（非端口，Agent 入口） | [L02-agent-api-gateway.md](L02-agent-api-gateway.md) |
| 3 | 消息队列层 | `message.bus` | [L03-message-bus.md](L03-message-bus.md) |
| 4 | 主 Agent 业务逻辑层 | `intent.resolver` | [L04-main-agent-orchestration.md](L04-main-agent-orchestration.md) |
| 5 | 子 Agent 业务逻辑层 | `orchestration.subagent` | [L05-sub-agent.md](L05-sub-agent.md) |
| 6 | Skills 层 | `orchestration.skill` | [L06-skills.md](L06-skills.md) |
| 7 | AI 网关层 | `model.provider`（端口消费方：路由 / 降级链） | [L07-ai-gateway.md](L07-ai-gateway.md) |
| 8 | 模型层 | `model.provider`（端口实现方） | [L08-model.md](L08-model.md) |
| 9 | MCP 网关层 | `orchestration.mcp` | [L09-mcp-gateway.md](L09-mcp-gateway.md) |
| 10 | 知识库层 | `knowledge.retriever` / `knowledge.indexer` | [L10-knowledge-base.md](L10-knowledge-base.md) |
| 11 | 记忆系统层 | `memory.semantic` | [L11-memory-system.md](L11-memory-system.md) |
| 12 | AI 配置中心 | `config.source` | [L12-ai-config-center.md](L12-ai-config-center.md) |
| 13 | AI 注册中心 | `config.registry` | [L13-ai-registry.md](L13-ai-registry.md) |
| 14 | AI 评估体系 | `eval.dataset` / `eval.judge` | [L14-ai-evaluation.md](L14-ai-evaluation.md) |
| 15 | AI 安全体系 | `security.threat` | [L15-ai-security.md](L15-ai-security.md) |
| 16 | AI 治理体系 | `audit.sink` | [L16-ai-governance.md](L16-ai-governance.md) |
| 17 | AI 弹性伸缩体系 | `metrics.source` | [L17-elastic.md](L17-elastic.md) |

### 端口归属说明

**SPI 里一共 16 个端口契约**，本表是它们与 17 层的**唯一权威映射**。三条容易被误解的规则：

1. **L01 / L02 不占端口** —— 它们是入口层（网关本体、Agent 对外 API），
   没有可替换的实现边界。文档里曾出现过的 `TrafficGatewayPort` / `AgentSessionPort`
   **在 `agent-platform-spi/` 中并不存在**，属于历史遗留的错误声明。
2. **L07 / L08 共用 `model.provider`** —— 一个端口可以有多个消费方，
   但只有一个归属实现边界；第 7 层是路由方，第 8 层是实现方。
3. **L11 的情景记忆不是端口** —— `EpisodicStore` 是能力侧 SPI 契约（`spi.memory`），
   没有独立 `PORT_ID`，因此不在端口清单里占位。

> 端口标识是 `agent-platform-spi/` 里的**契约常量**，例如 `ModelProviderPort.PORT_ID = "model.provider"`。
> 该映射由守护测试 `PortIdentifierConsistencyTest` 校验：SPI 每个 `PORT_ID`
> 必须在 `PortImplementationIds` 与 `ContractVerificationCatalog` 中有登记。

### 不属于端口的平台能力

有若干重要能力**不占端口**，因为它们在部署期没有可替换的实现选择。它们仍然属于某一层，只是不在上表里：

| 能力 | 归属层 | 契约位置 | 为什么不是端口 |
|---|---|---|---|
| 执行单元（会话 / 指令 / 消息 / 调用流水 / 检查点） | L04 | `spi.execution` | 执行事实的形态是平台自身的模型，不由部署方替换实现 |
| 副作用安全（幂等边界 / 重试策略 / 查证三态 / 发件箱） | L04 | `spi.execution` | 是执行语义的约束，而非可替换的技术选型 |
| 恢复（分流 / 续跑计划 / 迟到处置） | L04 | `spi.execution.recovery` | 同上 |
| 审批门禁（风险分级 / 审批单 / 放行） | L04 | `spi.guardrails` | 审批存储可替换，但门禁判断本身是平台语义 |
| 可观测性与评估（脱敏 / 追踪 / 度量 / 评估） | L17 | `spi.observability` | 导出后端可替换，隐私与口径规则不可替换 |

> **判断标准**：能问「你们家用的哪个实现？」才叫端口。
> 执行单元的答案是「平台自带的模型与语义」，所以它不是端口；
> 而它<b>用到的存储</b>（执行存储、审批存储）是可替换的。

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
