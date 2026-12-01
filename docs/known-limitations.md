# 已知限制清单

本文档列出**本期不覆盖的能力及其原因**。

**为什么要有这份清单**：政企项目的评审与采购环节，最忌讳的是「以为支持」—— 评审时被问到信创、多 Agent 集群、知识图谱，团队含糊其辞，等到 POC 阶段才暴露缺口，那时已经产生了沉没成本。一份诚实的限制清单能换来更快的信任，也把「适配待立项」这类工作显式化，而不是含糊地滑过去。

本清单与 `openspec/changes/add-pluggable-ai-platform-layers/proposal.md` 的「明确不在本次范围」**逐条对应**。

---

## 一、信创数据库适配 —— 仅有抽象扩展点，未做实际适配与验证

| 项 | 说明 |
|---|---|
| **状态** | 🔶 抽象已就绪，适配未实现 |
| **对应 ADR** | [ADR-0010](adr/ADR-0010-xinchuang-abstract-only.md) |
| **已具备** | `SemanticMemoryStorePort` / `KnowledgeRetrieverPort` / `KnowledgeIndexerPort` 契约已定义；`PgVectorSemanticMemoryAdapter`、`PgVectorRetrieverAdapter`、`PgVectorIndexerAdapter` 等 pgvector 实现已交付并通过契约测试 |
| **未具备** | 达梦 / 金仓 / OceanBase 等信创数据库的实际适配代码；信创环境下的性能调优数据；信创向量的向量类型兼容方案 |
| **原因** | **无真实环境可验证。** 强行产出无法验证的适配代码，它会被后来者当作参考实现，而那份代码里的假设（SQL 方言、类型映射、事务语义、索引行为）在真实信创环境里全是错的 |
| **降级路径** | 外部向量库 + 关系库双写（已写入文档） |
| **后续动作** | 待有信创环境后**单独立项**，届时以 `adapter` 模块新增实现的方式接入，契约层与业务层零改动 |

**给使用者的判断依据**：如果你的项目**必须**跑在信创数据库上，本骨架的当前价值在于 —— 接入时你不需要改契约、不需要改业务代码，只需要写一个 `adapter` 实现并补齐契约测试。骨架**加速**你的适配工作，但不**免除**你的适配工作。

---

## 二、多 Agent 集群级协同

| 项 | 说明 |
|---|---|
| **状态** | 🔶 单体编排已具备，集群协同未做 |
| **对应 ADR** | —（沿用方案文档 §1.4 边界） |
| **已具备** | 第 4/5 层的编排与子 Agent 派发（`SubAgentExecutorPort` 两阶段派发契约、`SkillExecutionPort` 技能执行契约）；跨进程的消息总线端口化实现 |
| **未具备** | Agent 集群的选主、脑裂处理、跨集群任务迁移、分布式一致性协调 |
| **原因** | 集群协同的复杂度主要来自**状态与一致性**，而这两件事在没有真实集群负载与故障注入环境时做出来的东西无法验证 |
| **后续动作** | 有实际集群规模需求时立项 |

---

## 三、知识图谱引擎

| 项 | 说明 |
|---|---|
| **状态** | 🔶 实体关系以本体 + 结构化记忆承载，未引入图数据库 |
| **对应 ADR** | — |
| **已具备** | 本体层的实体与关系定义；结构化记忆的存取端口（`LongTermStore` / `SemanticMemoryStorePort`）；BI 语义层的实体映射表 |
| **未具备** | 图数据库引擎（Neo4j / NebulaGraph / TuGraph 等）；图遍历查询；图上的路径推理 |
| **原因** | 引入图数据库会**新增一套存储与查询模型**，与既有的本体 + 结构化记忆形成双轨。而当前场景（智能问数、知识检索）的图需求尚未被验证 —— 在没有真实图查询负载时引入图引擎，是为想象中的需求付成本 |
| **后续动作** | 若出现「多跳关系推理」的真实场景，且关系数据规模确实超出结构化存储能力，再立项 |

---

## 四、前端控制台

| 项 | 说明 |
|---|---|
| **状态** | 🔶 仅提供 API 与脚本，未提供前端界面 |
| **对应 ADR** | —（沿用方案文档 §1.4 边界） |
| **已具备** | 全部后端能力与 API；`agent-platform-bi` 的问答 API；健康检查与数据重置脚本 |
| **未具备** | 管理控制台、问答 Web 界面、指标看板、提示词管理界面 |
| **原因** | 前端与后端的技术栈、迭代节奏、团队归属都不同，混在一个仓库里会让两边都难做。前端属于独立的交付物，不该由后端骨架「顺手带一个」 |
| **后续动作** | 前端可基于本骨架的 API 独立开发；若企业已有前端技术栈，直接对接即可 |

---

## 五、模型自训练与微调

| 项 | 说明 |
|---|---|
| **状态** | 🔴 明确不在范围 |
| **对应 ADR** | — |
| **已具备** | 模型访问端口化（`ModelProviderPort`）；多供应商路由；降级链；成本与配额控制 |
| **未具备** | 训练任务管理、数据集版本管理、模型权重存储、在线学习、A/B 分流 |
| **原因** | 微调能力属于**模型平台**而非**应用平台**的职责。本骨架保证「模型可替换」，企业可以接自己的模型平台 |
| **后续动作** | 与既有 MLOps 平台集成 |

---

## 六、第 1/3/8 层自身不实现

| 项 | 说明 |
|---|---|
| **状态** | 🔶 仅做平台侧适配与降级 |
| **对应 ADR** | — |
| **已具备** | 第 1 层 `TrafficGatewayPort`、第 3 层 `MessageBusPort`、第 8 层 `ModelProviderPort` 的契约与适配实现（含降级实现） |
| **未具备** | Higress / APISIX 网关本体、RocketMQ / Kafka Broker 本体、各家模型服务本体 |
| **原因** | 这些是**通用基础设施**，自研没有价值 —— 企业已有或可采购。平台的价值在于「如何接入它们」而不是「自己造一个」 |
| **后续动作** | 无需动作 |

---

## 七、逐层独立部署 profile 的服务拆分编排

| 项 | 说明 |
|---|---|
| **状态** | 🟡 profile 已可运行；每服务的独立编排清单顺延 |
| **对应 ADR** | [ADR-0007](adr/ADR-0007-layering-vs-deployment-unit.md) |
| **已具备** | 17 层代码结构本身；两个 profile 均已交付：`default`（`gateway` / `agent-runtime` / `platform-support` / `knowledge-memory` 四个单元）与 `layer-by-layer`（17 个单元，每层一个）；`DeploymentManifest` 描述「哪个进程承载哪个部署单元」；两个 profile 均能真实启动且端到端链路行为一致 |
| **未具备** | 每个部署单元<b>各自的</b> docker-compose / k8s 清单、健康检查端点拆分、扩缩容策略 |
| **原因** | profile 决定「逻辑上有哪些进程边界」，而编排清单是<b>部署形态</b>层面的产物 —— 它取决于企业用的是 compose 还是 k8s、用的什么监控体系。本平台交付的是 profile 与清单<b>模型</b>，企业按自己的编排体系把模型实例化即可 |
| **后续动作** | 用 `DeploymentManifest` 生成企业自己的编排清单；`/api/v1/deployment/topology` 可用于核对运行中的拓扑是否符合预期 |

---

## 八、其他次要限制

| 限制 | 说明 |
|---|---|
| **工脚手架的端口模板** | `agent-platform-archetype` / `agent-platform-maven-plugin` 生成的工程骨架尚未内置「新增端口 + 契约测试」的模板脚手架，需手工参照 `docs/secondary-development.md` 的步骤 |
| **契约测试纳入发布门禁** | `*ContractTest` 已在单测中运行；契约测试门禁已在<b>装配期</b>生效（未通过契约测试的实现不得进入装配，`PortContractGate`），但尚未接入 CI 的发布门禁（`maven-plugin` 的 `validate` / `package` 阶段） |
| **BI 应用的澄清多轮** | 澄清轮次上限与兜底路由已在契约层定义（`IntentResolverPort.Constants.CLARIFICATION_THRESHOLD`），BI 应用的完整多轮会话编排尚未实现 |
| **演示环境的密钥管理** | Docker Compose 演示使用明文口令并设置了 `BI_ALLOW_PLAINTEXT_SECRETS=true`；**生产部署必须接入密钥管理服务** |
| **单库多 schema** | 演示脚本使用单库 `agent_platform_bi`；生产建议按租户或业务域分库，schema 级隔离未实现 |
| **消息总线已接入装配层**（本期已修） | `MessageBusPort` 的四个实现（内存 / 文件 / Kafka / RocketMQ）都通过同一份 `MessageBusContract` 断言，且已被登记进契约验证清单与装配期门禁；但原先 `agent-platform-core` 与 `agent-platform-server` 的<b>主源码中没有消息总线的装配点</b>，实现未被任何生产路径实例化。因此 Docker Compose 里的 `BI_MESSAGE_BUS_TYPE` 等四个环境变量<b>没有读取点</b>，「换消息队列只改 adapter」这件事只兑现到<b>契约层与适配层</b>，未到装配层。<br><b>已修</b>：① 新增能力侧落点 {@code MessageBusRegistry}（部署级默认总线 + 降级事实），由 {@code DefaultCapabilityWiring} 在装配期登记；② 新增 {@code MessageBusPortBinder}，把端口解析出的实现接进该注册表；③ 绑定器已进 {@code CapabilityPortBinderRegistry} 的默认集合，与其余 5 个绑定器同路径生效；④ Docker Compose 里指向<b>不存在实现</b>的 {@code BI_MESSAGE_BUS_TYPE: rabbitmq} 已撤下（RabbitMQ 无对应 adapter），改为不配置该项并注明接入方式，避免「配了却静默走降级」。<br><b>因此现在可用</b>：部署配置（{@code agent-platform.ports.message-bus.implementation}）选中的消息总线实现<b>真的被装配期实例化并登记为部署级默认总线</b>；绑定结果与降级原因一并进装配快照的 {@code portBindings} 段，运行期可查「当前这条总线是不是降级的」。<br><b>仍然存在的边界</b>：平台内部目前<b>没有</b>主动走异步消息路径的调用方 —— 总线被装配并可被外部取用，但平台自身不通过它发消息。要让「第 3 层真的在跑」还需要有业务场景去用它 |
| **端口实现到能力侧的桥接已接入装配主路径**（本期已修） | 端口解析原先只回答「选了谁」，<b>没有回答「接到了哪里」</b> —— 解析出的实现与能力实际使用的实现是两个东西，症状是「部署配置选了 pgvector，能力侧却还在用本地词形检索」，而配置与代码看起来都对，排查方向被彻底引偏。<br><b>已修</b>：① 新增能力侧落点集合（{@code CapabilitySideTargets}）与绑定上下文（{@code DefaultPortBindingContext}），让装配期创建出来的能力侧注册表<b>够得着</b>；② 新增 {@code CapabilityPortBinderRegistry} 与 6 个绑定器（知识检索 / 语义记忆 / MCP 工具调用 / 威胁扫描 / <b>消息总线</b> / 模型供给），把解析结果接到能力侧注册表；③ 绑定必须发生在能力 {@code apply} <b>之前</b> —— 能力 apply 时已按配置解析出生效后端，绑定晚于 apply 就接不上；④ 绑定结果经 {@code PortBindingRecord} 写进装配快照的 {@code portBindings} 段。<br><b>因此现在可用</b>：部署配置选中的检索 / 记忆 / MCP 调用 / 技能扫描 / 消息总线实现<b>真的被运行期路径调用到</b>；快照能同时回答「用了哪个实现」与「它进了哪个能力」。<br><b>仍然存在的边界</b>：其余 9 个端口（配置来源 / 配置注册中心 / 审计出口 / 指标来源 / 评测数据集 / 评测评审 / 意图解析 / 技能执行 / 子智能体执行）在能力层<b>没有落点</b> —— 它们供评测流程、部署编排等非智能体运行期路径使用，不是缺陷 |
| **全量反应堆验证需要足够内存** | 本期的集成测试会真实拉起 Kafka broker、RocketMQ broker 与 PostgreSQL+pgvector 三类容器，每个容器内都是 JVM 或数据库进程；同时还有 surefire 的 fork 进程。在<b>物理内存低于约 8GB</b> 的机器上，全量并发跑 adapter 模块会被 OOM killer 终止，表现为「构建无输出地中断」而非明确的失败信息。**规避方式**：分模块验证（`mvn -pl <模块> test`），或错开时间跑多个容器型集成测试。本机实测：adapter 模块单独跑 381 条用例全绿（0 失败 0 跳过），全量并发时因内存不足被终止 |
| **镜像构建未在受限网络下端到端跑通** | 交付用的两个基础镜像（`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`）在<b>走企业代理的受限网络</b>里无法完成下载：官方源与国内镜像源均表现为「拉取层长时间零进展」，代理会掐断长连接。因此<b>「全新机器上按手册跑通」这条验收尚未在本机实跑闭环</b>。<br><b>已验证到的程度</b>：用探针镜像在 Docker 内实际执行断言，确认了「构建上下文 = 仓库根」「{@code .dockerignore} 生效（编译产物未进上下文）」「两个 Dockerfile 的全部 COPY 源路径可解析」三件事 —— Docker 实测 {@code transferring context: 93.83kB 0.2s done}。<br><b>未验证到的</b>：builder 阶段的 {@code mvn package} 未真实执行过。<br><b>在网络正常的机器上</b>，{@code docker compose build --progress=plain} 应当能直接给出答案 |
| **模型标识的前缀已由平台自动补全**（本期已修） | 框架按 {@code <厂商>:.+} 匹配厂商提供方，而平台原先把 {@code model.model} <b>原样</b>传给框架、{@code model.provider} 从不参与拼接 —— 定义里写 {@code model: gpt-4.1} 会在装配期得到「模型未找到」。<br><b>已修</b>：{@code DefaultCapabilityRegistry.applyIdentity} 现在按 {@code model.provider} 自动补前缀（{@code openai} + {@code gpt-4.1} → {@code openai:gpt-4.1}），已带前缀时原样使用、不重复拼接，{@code provider} 为空时也不猜厂商。<br>配套改动的测试替身（{@code TestModel} / {@code RuntimeTestModel} / {@code E2eTestModel}）也改为<b>带前缀注册</b> —— 替身必须与生产真实走的路径同形态，否则测试验证的不是生产行为 |
| **平台自有的模型实现已接到智能体执行路径**（本期已修） | 平台在 {@code model.provider} 端口下有<b>生产实现</b>（{@code HttpModelProvider}）与<b>降级实现</b>（{@code FixedResponseModelProvider}），二者都实现平台自己的 {@code ModelProviderPort}；{@code AiGatewayPort} 的降级链编排（{@code AiGatewayAdapter}）也已完成并通过契约测试。<br><b>已修</b>：新增 {@code PlatformModelBridge}（框架侧 {@code Model} → 平台侧 {@code AiGatewayPort}）与 {@code ModelBridgeRegistrar}（发布进框架 {@code ModelRegistry}），由 {@code ModelAssemblyWiring} 在<b>装配期</b>决定是否发布。<br><b>因此现在可用</b>：① 平台 {@code HttpModelProvider} 的可配置 base URL / {@code Authorization} 头 / token 用量统计<b>生效</b>；② 平台<b>降级模型生效</b> —— 模型服务不可用时返回降级响应而非直接失败；③ 降级链编排<b>落在执行路径上</b>。<br><b>仍未闭环的一点</b>：框架侧的创建期上下文（{@code apiKey} / {@code baseUrl}）目前是<b>折叠进请求选项</b>传给平台侧提供方，而不是走平台端口契约的独立字段 —— 端口契约本身未变 |
| **MCP STDIO 启动命令的引号处理**（本期已修） | {@code StdioMcpClient} 原先按空白切分启动命令，<b>不识别引号</b> —— 而配置侧按 shell 惯例用引号包裹可执行文件路径（路径含空格时必需）。结果是引号残留在参数里，进程启动时把 {@code "C:\Program"} 当成可执行文件，报「No such file or directory」。<br><b>为什么本地不易暴露</b>：多数 Linux 环境的 JDK 路径不含空格，切分结果恰好正确；<b>Windows 的 {@code C:\Program Files\...} 必然触发</b>。<br><b>已修</b>：{@code parseCommand} 改为支持双引号 / 单引号包裹，引号内的空白不切分，引号可与无引号片段拼接。并补了守护用例 —— 用<b>必含空格</b>的临时目录构造场景，让「引号处理」成为被显式断言的行为，而不是环境的巧合 |
| **RocketMQ 首次发布的路由未就绪**（本期已修） | RocketMQ 的主题由首次投递消息时自动创建，但「broker 上已有主题」与「名称服务器上已有该主题的路由」<b>不是同一时刻</b> —— 路由要等名称服务器与 broker 的周期同步才会出现。此时直接发送，broker 找不到目标队列，返回「No route info of this topic」，消息<b>直接丢失</b>（不是延迟）。<br><b>为什么本地不易暴露</b>：订阅路径本来就有路由重试，发布路径没有 —— 因此只有<b>每个新主题的第一条消息</b>会撞上这个窗口；同一批容器里前面的用例若已建好同名主题，后续用例就侥幸通过。<br><b>已修</b>：发布路径新增 {@code sendWithRouteWait} —— 识别「路由未就绪」后按间隔重试直到超时窗口；<b>broker 明确拒绝消息（{@code MQBrokerException}）时直接上抛</b>，不做无谓重试（否则真实故障会被重试掩盖） |
| **消息总线契约断言的主题隔离**（本期已修） | 消息总线契约套件原先让所有断言共用固定主题（{@code contract.topic}）。多数断言的前提是「该主题上没有待消费消息」，而前一条断言刚发出去的消息还在队列里 —— 断言会读到<b>残留消息</b>，失败原因与被测行为<b>毫无关系</b>。<br><b>为什么这类缺陷极其隐蔽</b>：它只在「发布真的成功」时出现 —— 若发布静默失败（消息从未入队），残留就不存在，断言反而通过。因此它往往在<b>修复了发布缺陷之后</b>才暴露，看起来像是「修复引入了新问题」。<br><b>已修</b>：每条需要「无消息」前提的断言都改用<b>每次调用都不同</b>的主题（{@code uniqueTopic}），使前提确定成立；固定主题常量与另一主题常量一并移除 |
| **知识索引端口已补齐生产实现**（本期已修） | {@code knowledge.indexer} 端口原先<b>只有契约、没有实现</b> —— 端口清单里它是一个空壳：声明了可替换的边界，却没有任何可替换的东西。后果是「知识入库」这件事在生产路径上<b>无法执行</b>，只能退到本地词形检索。<br><b>已修</b>：① 新增生产实现 {@code PgVectorIndexerAdapter}（pgvector，支持 upsert / 按源删除 / 全量重建）与降级实现 {@code InMemoryIndexerAdapter}（显式标记 {@code degraded=true}）；② 补齐 {@code VectorSqlDialect.upsertStatement}，让 upsert 在 PostgreSQL 与 H2 上都能跑，从而用 H2 做<b>持久化语义</b>的契约测试，不必依赖实时容器；③ 三个清单表（{@code PortImplementationIds} / {@code PortImplementationCatalog} / {@code ContractVerificationCatalog}）同步登记。<br><b>顺带修掉的一个潜伏缺陷</b>：{@code PortImplementationCatalog} 的默认向量维度原为 768，而迁移脚本声明的是 {@code vector(1536)} —— pgvector 适配器会在实例化时抛 {@code IllegalArgumentException}，被解析器吞掉后<b>静默降级</b>到内存实现。维度已统一为 1536，这类「配好了却悄悄降级」的情况不再发生 |
| **17 层端口映射已统一**（本期已修） | 三份文档对「哪一层对应哪个端口」的表述<b>互不一致</b>，且其中出现了<b>根本不存在的端口</b>：{@code TrafficGatewayPort}、{@code AgentSessionPort}（第 1/2 层）、{@code EpisodicStorePort}（第 11 层）。<br><b>为什么这属于缺陷而不只是措辞问题</b>：读者按文档去 SPI 里找这些契约时<b>找不到</b> —— 文档承诺了一个可插拔边界，而那个边界不存在，「二次开发时替换它」的动作因此无法执行。<br><b>已修</b>：以 SPI 实际存在的 <b>16 个 {@code PORT_ID}</b> 为准，统一了根 {@code README.md}、{@code docs/layers/README.md}、{@code docs/layers/L01–L17} 各层文档头部，以及落地方案附录 A2 与其决策表。三条口径已写进文档：① 第 1/2 层是入口层，<b>不占端口</b>；② 第 7/8 层<b>共用</b> {@code model.provider}（一个端口可有多消费方，但只有一个归属实现边界）；③ 第 11 层的情景记忆走能力侧契约 {@code EpisodicStore}，<b>没有 {@code PORT_ID}</b>，不占端口。<br><b>防复发</b>：新增守护用例 {@code PortIdentifierConsistencyTest}，断言 SPI 每个 {@code PORT_ID} 都必须在 {@code PortImplementationIds} 与 {@code ContractVerificationCatalog} 中有登记 —— 端口契约与清单从此不能再各说各话 |
| **演示环境的消息总线选型与实现不一致**（本期已修） | Docker Compose 里原先设了 {@code BI_MESSAGE_BUS_TYPE: rabbitmq}，但平台<b>没有</b> RabbitMQ 的 adapter 实现 —— 该环境变量也<b>没有任何读取点</b>。结果是演示环境配了一个不存在的实现，却毫无提示地继续跑。<br><b>已修</b>：撤下该变量并注明接入方式（改用 {@code agent-platform.ports.message-bus.implementation} 选中 Kafka / RocketMQ / 文件 / 内存），同时修正了指向<b>不存在 ADR</b> 的 {@code ADR-0003-message-bus-port.md} 引用。<br><b>仍然存在的边界</b>：演示环境仍然预置了 RabbitMQ 容器，但平台本次<b>不</b>通过它收发消息 —— 要接 RabbitMQ 需新增一个 {@code adapter} 实现（契约 + 实现 + 契约测试），而非改一行配置 |
| **闭环层的四条 Loop 尚未接入真实 Agent 编排** | 第 18 层（多智能体闭环）的<b>平台语义</b>已完整交付并可验证：状态机与推进权矩阵（代码常量固化）、状态序列合法性、证据准入、版本三元组一致性、追加式任务表（JDBC / 内存态）、Git 平台双适配器（Gitea / GitLab / 降级）、部署级端口绑定与装配期校验、四条 Loop 的 AgentSpec 定义、端到端验证脚本。<br><b>仍未闭环的一点</b>：FIND / FIX / VERIFY / ASSET 四条线的<b>实际执行体</b>（谁去跑用例、谁去改代码、谁去提 MR）目前是<b>由验证脚本扮演</b>的，而不是由平台上装配的真实 Agent 扮演的。四份 AgentSpec 已就位且经 schema 逐字校验，但<b>还需要一层「Loop 编排器」</b>把「任务表里的待办」分派给对应的已装配 Agent —— 该编排器<b>本期未实现</b>。<br><b>为什么这不是「闭环没做完」</b>：闭环的<b>约束与证据</b>（分权、准入、版本绑定、不可覆盖）已由代码强制，与「谁来执行」正交。把执行体换掉，约束依然生效 —— 这正是分层的目的。<br><b>接入时要做的事</b>：实现一个 Loop 编排器，轮询任务表的待办（{@code LoopTaskTablePort.findTasks}），按接手业务线（{@code LoopOrchestrator.handoffLineOf}）把任务投给对应 Agent，并把 Agent 的产出经 {@code /api/v1/loop/tasks/{id}/advance} 推进状态 |
| **闭环层的资产沉淀尚未产出真实候选** | ASSET 线在<b>契约层</b>已定义清楚：产出回归资产候选（步骤、前置条件、业务断言），候选经<b>既有的技能策展双闸门</b>晋升（安全扫描未通过不晋升、待审批不自动晋升）。<br><b>仍未闭环的一点</b>：端到端验证脚本目前断言的是<b>状态轨迹与证据链</b>，<b>没有断言「资产候选被产出且走完双闸门」</b> —— 因为「从跑通路径提取候选」这一步需要真实的用例执行产物（步骤脚本与断言），而当前验证脚本是<b>直接驱动状态流转</b>的，没有产出可提取的路径。<br><b>接入时要做的事</b>：在 FIND/VERIFY 线真正跑完用例后，把用例步骤与断言结构化产出为 {@code SkillCandidate}，交由 {@code SkillCapability.promote} 走策展流程 |
| **闭环验证的本地编排用 Gitea 而非 GitLab** | 第 18 层的 Git 平台端口提供 Gitea 与 GitLab 两个实现，二者由<b>同一套契约测试</b>（{@code GitPlatformContract}）覆盖。<br><b>本地编排用 Gitea 的原因</b>：本机总内存 7.9GB / 可用 1.9GB，而 GitLab CE 的镜像体积与初始化内存需求都远超这个余量；Gitea 的资源占用低一个数量级。<br><b>未验证到的一点</b>：GitLab 实现<b>只在契约测试层面</b>验证过（在模拟 HTTP 服务上），未在<b>真实 GitLab 实例</b>上跑过端到端 —— 真实实例的 CI 触发行为（Pipeline）与 Gitea（Actions）存在差异。<br><b>生产切换</b>：改部署配置 {@code agent-platform.ports.loop-git-platform.implementation} 为 {@code loop.git.platform.gitlab} 即可，闭环代码一行不改 |
| **闭环编排路径此前从未真正跑通**（本期已修） | 端到端验证此前一直走「手工起进程 + {@code -SkipCompose}」——<b>而那恰恰不是新用户会走的路</b>。切到编排路径后暴露一个真实缺陷：<b>Git 平台跑在降级实现上</b>（{@code gitPlatformDegraded: true}）。<br><b>为什么这个缺陷特别危险</b>：编排文件把 Git 平台实现写成了 gitea，令牌来自环境变量 {@code LOOP_GITEA_TOKEN} —— 而<b>没有任何自动化手段能自己长出令牌</b>（Gitea 的令牌明文只在创建时返回一次）。降级是<b>合法</b>的部署形态，平台<b>不会报错</b>。于是「编排跑通了」与「闭环真的接了 Git 平台」成了两件事 —— 这正是「配置写了却不生效且不报错」那类缺陷的又一次现身。<br><b>已修</b>：新增一次性准备服务 {@code gitea-provision} —— ① 建管理员账号；② 重建访问令牌并落到共享卷（compose 无法在服务之间传环境变量，而令牌明文不可取回）；③ 建仓库。{@code platform} 的入口脚本<b>读不到令牌就直接失败</b>，而不是带着空令牌降级着跑。<br><b>为什么准备任务必须是独立服务且先于 platform</b>：令牌明文只在创建时返回一次，不能「需要时再取」；而 platform 启动时就要用令牌装配适配器 —— 令牌晚到一步，platform 就已经降级了。<br><b>准备任务踩到的四个坑，报错全部指向别处</b>：① 用 {@code localhost} 访问 Gitea —— 但它是<b>另一个容器</b>，空等到超时，报错只是「not ready in time」；② 不共享 Gitea 数据卷 —— SQLite 库是空的，建出的账号在真正的 Gitea 那边根本不存在；③ CLI 不能以 root 运行 —— 但共享卷写权限属于 root，两个要求正好相反，故容器保持 root、只把 CLI 那一步降权到 git；④ BusyBox 的 {@code su} 只接受 {@code su -c '命令'}，{@code su git -c env ...} 被理解成 {@code su -username}，报错「unrecognized option: username」。<br><b>现状</b>：编排路径已实测跑通 —— 接线状态两条端口均<b>非降级</b>，闭环轨迹 {@code todo → done → resolve}，状态记录落 Postgres（角色 find/fix/verify 正确），Gitea 仓库由准备任务自动创建。 |
| **本机内存不足时 Docker Desktop 会被 OOM 杀掉** | 实测在可用内存 1.9GB 时跑闭环编排，<b>Docker Desktop 直接崩溃</b>（WSL2 后端停止）。现象是「docker 命令报 npipe 连不上」，看起来像 Docker 坏了，实际是内存不足。<br>同时两个 JVM 同时启动会<b>启动极慢</b>：被测应用实测 <b>145 秒</b>、平台 <b>127 秒</b>（常规预期 10–20 秒），容器进程 CPU 占用飙到 88%–214% —— 看起来像「卡住了」，其实在 GC 循环里。<br><b>已做的适配</b>：① 验证脚本不用 {@code docker compose up --wait}（其健康检查窗口按「进程启动」设，不反映「能否对外提供接口」），改为自行探测就绪且窗口放宽到 <b>10 分钟</b>；② 内存约束文档补上实测耗时与「可用内存需拉到 3GB 以上」的规避建议。 |
| **端口部署配置对「任意段数」端口标识生效**（本期已修） | 端口配置键 → 端口标识的映射原先只替换<b>首个</b>短横线。那条规则只对<b>两段</b>端口标识成立（{@code message-bus} → {@code message.bus}），而闭环的两条端口是<b>三段</b>的（{@code loop.task.table} → {@code loop-task-table}）—— 只换首个短横线会得到 {@code loop.task-table}，与真实端口标识对不上，该端口的<b>整段配置静默失效</b>。<br><b>为什么症状在两段端口上永远不暴露</b>：两段端口在两种规则下结果相同，缺陷只在三段及以上端口上现形。<br><b>已修</b>：映射规则改为全部短横线换点，并保持<b>可逆</b>；新增守护用例断言三段端口的映射与往返一致性。<br><b>顺带修掉的第二处</b>：Spring 的 {@code Binder} 把<b>带点的键</b>当成<b>嵌套路径</b>，而「实现标识」本身就是带点的字符串（{@code loop.task.table.jdbc}）—— 它的点不是路径分隔符。于是 {@code options.loop.task.table.jdbc.jdbc-url} 被拆成五层嵌套，「实现标识」只剩 {@code loop}，参数被埋进三层里。<b>症状极其隐蔽：绑定成功、解析成功、降级成功</b> —— 只是「配置选了 JDBC，实际跑的是内存态」。<br><b>已修</b>：实现参数改走<b>扁平属性源</b>（{@code EnumerablePropertySource} 的键原样，不被拆成路径），按<b>已知前缀</b>切分 —— 端口标识与实现标识取自 {@code PortImplementationIds} 清单，不硬编码第二份事实（两份必然漂移）。扁平解析结果是<b>权威来源</b>，整体替换嵌套绑定的残留：残留里的实现标识全是残缺的（{@code loop}、{@code knowledge}），留着会让「某实现缺少必填参数」这条报错以<b>错误的实现名</b>出现，把排查方向引偏。 |
| **闭环部署接线的落点注册表与绑定同源**（本期已修） | 部署级端口绑定原先在 Starter 的自动配置里，而闭环的两个落点注册表由闭环层的自动配置创建 —— 二者分属不同装配单元，「绑定写入的对象」与「门面读取的对象」是否同一个，只能靠<b>装配顺序</b>保证。<br><b>症状</b>：绑定确实写进了实例 A，门面读的是实例 B，B 永远是空的，于是门面报「闭环任务表端口未接入」，而<b>日志里看不出任何异常</b>。<br><b>已修</b>：注册表与部署级绑定一并移入<b>同一个装配单元</b> —— 「谁写谁读」应当是同一个类里的局部事实，而不是跨装配单元的隐式约定。闭环层改为<b>注入</b>这两个注册表，容器里始终只有一份。<br><b>防复发</b>：新增<b>容器级</b>守护用例 {@code LoopClosureWiringTest}。为什么逐类单测发现不了：校验器、门面、绑定器<b>各自的行为都是对的</b>，错的是「它们之间拿到的是不是同一个对象」—— 只有真起容器才能暴露这一点。断言必须<b>经由消费方</b>（门面推进路径）而不是直接查注册表：直接查注册表在实例错配时同样成立，因此不构成有效断言。 |
| **闭环接线状态此前只暴露两个布尔值**（本期已修） | {@code /api/v1/loop/wiring} 原先只返回 {@code taskTableConnected} / {@code taskTableDegraded} 两个布尔值。只报告「已降级」而不报告「降级成了什么」，部署者无从判断处置方向 —— 而「配置选了 JDBC，实际跑的是内存态」这类问题，定位的第一步就是确认实际生效的实现标识。<br><b>已修</b>：接线状态现在同时返回每条端口的<b>实际生效实现标识</b>与<b>降级原因</b>，与平台既有的「降级必须显式可见且可定位」铁律一致。<br><b>这一处的价值在实战中兑现了</b>：正是靠补齐后的降级原因（而非布尔值），才定位到上面三条缺陷的真实病因。 |
| **闭环任务表的集成测试曾长期以跳过状态存在**（本期已修） | 闭环任务表的 PostgreSQL 集成测试此前因本机 Docker 不可用，<b>整类以 Skipped 呈现</b> —— 断言从未真正跑过，因此它<b>不构成</b>对「追加式语义」的守护。Docker 可用后暴露出一个被掩盖的缺陷：测试类只启动一次容器，而多条测试用<b>固定</b>的记录标识（{@code r1}）与任务项标识（{@code t1}），两条测试都往 {@code t1} 写 {@code r1} —— 记录标识是主键，第二条测试就撞唯一约束。<br><b>症状极具误导性</b>：报错是「duplicate key value violates unique constraint」，看起来像适配器有 bug，实际是测试自身没隔离。<br><b>已修</b>：每条测试前清空闭环三张表（三张表在同一条语句里清空 —— 状态记录表对任务项表有外键，分开清空会被 PostgreSQL 以「外键约束」为由拒绝）。<b>为什么清空而不是让标识随机化</b>：随机化会让断言变模糊 ——「轨迹返回三条」里的三条是哪三条？清空让每条测试都从确定的初始状态出发。<br><b>现状</b>：该类 <b>8 条从全部 Skipped 变为全部真正执行并通过</b>。顺带修正一处与枚举名混淆的断言（角色标识是稳定标识 {@code find}，不是枚举名 {@code FIND}）。 |

---

## 附：本期**已完整交付**的能力（避免误解）

以下能力**不在**限制清单里，因为本期确实交付了：

- ✅ 17 组端口契约（`spi` / `spec` 层零厂商 SDK，由 Enforcer + 字节码扫描双重守护）
- ✅ 每组端口的生产实现与降级实现，通过统一的契约测试套件验证
- ✅ 端口到实现的注册表解析、优先级选择、装配快照与降级可见性
- ✅ 智能问数完整链路：意图识别 → 澄清 → 语义解析 → SQL 生成 → 只读护栏 → 置信度标注 → 溯源
- ✅ BI 本体的四要素定义、四类特有校验规则、反向抽取路径
- ✅ 一键启动编排、演示数据（含口径自检）、健康检查脚本、数据重置脚本
- ✅ 17 层逐层讲解、二次开发指南、10 篇 ADR
