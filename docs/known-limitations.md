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
| **契约验证登记文件的工作区隔离**（本期已修） | 契约验证登记文件原先使用<b>全局固定名</b>（{@code %TEMP%/agent-platform-contract-verified.txt}）且<b>只追加不清空</b>。这带来两个真实问题：<br>① <b>并行工作区互相污染</b>：同一台机器上并行开发的多个 git worktree（乃至不同项目的副本）把登记写进<b>同一份文件</b>。一个分支引入的实现会被另一个分支的清单核对读到，表现为「清单与实际登记不一致」这类<b>与被测行为毫无关系</b>的失败。<br>② <b>凭据被冒用</b>：别的分支已登记的实现会<b>冒充</b>本分支的验证凭据，让装配期门禁放行本分支<b>从未跑过</b>契约的实现 —— 那正是这份登记文件存在的意义所在被推翻。<br><b>为什么 CI 上看不到</b>：CI 每次是全新机器，临时目录里没有别人的残留，污染无从发生 —— 这类缺陷只在<b>长期使用的开发机</b>上才暴露。<br><b>已修</b>：登记文件按<b>工作区标识</b>隔离，文件名是工作区标识的 SHA-256 摘要。工作区标识由父 pom 通过 surefire 注入（反应堆根目录）—— 之所以不能直接用工作目录，是因为 surefire 的默认工作目录是<b>各模块的 basedir</b>，写入方（adapter 模块）与读取方（core 模块）会落到不同文件，门禁将永远读到空登记，守卫被<b>静默削弱</b>。非 surefire 环境（IDE 直接运行单个测试类）退回工作目录作为兜底 || **配置向导页面从未进入仓库**（本期已修） | {@code ConfigWizardPageContractTest} 守护「配置向导页面 / Archetype / Plugin 三方共用同一结构」这条要求 —— 页面改了字段而契约没改，本守护立刻失败。但页面这份<b>手写的 HTML + JavaScript</b> 源码<b>从未被提交进仓库</b>，而是长期存放在仓库目录<b>之外</b>的原始需求文档区（{@code docs/agent-platform/}）。守护用例从模块目录逐级向上查找该文件，<b>查找路径会越过仓库根目录一直走到文件系统上层</b>，因此在本机恰好命中了那份仓库外的副本 —— <b>本地永远绿，CI 永远红</b>。<br><b>为什么这是个真缺陷而不只是「忘了提交」</b>：① 克隆仓库的人<b>拿不到</b>配置向导页面 —— 而它正是用户接触平台的<b>第一个界面</b>，Archetype 与 Maven Plugin 都在产出与它同构的配置；② 守护用例实际校验的是一份<b>谁也改不到的</b>文件 —— 它看似在守护契约，实则永远校验不到真实产物，门禁<b>形同虚设</b>。<br><b>为什么此前无人察觉</b>：失败只发生在<b>干净环境</b>上；开发机的目录结构恰好掩盖了它。<br><b>已修</b>：把配置向导页面<b>纳入仓库</b>（{@code docs/agent-platform/脚手架配置向导.html}），使「克隆即可获得」；并<b>收紧查找范围</b> —— 向上查找<b>一旦越过仓库根目录即停止</b>，不再依赖仓库之外的目录布局，同时让「文件不在仓库内」这类缺失<b>立刻显式失败</b>，而不是被上层目录里的同名文件悄悄顶替 |
| **CLI 沙箱用例的死锁判定阈值过紧**（本期已修） | {@code CommandLineRunnerTest} 的用例要验证的是「父进程与子进程在 stdout/stderr 上<b>不会互等死锁</b>」。它用「子进程在超时前未返回」来判定死锁 —— 这在原理上成立，但<b>阈值定得太紧</b>：原实现中读取上限只有 20 秒，而每次调用都要<b>拉起一个完整的 JVM 子进程</b>（{@code java -cp ...}）。在 CI 上，单元测试还要与容器集成测试（Docker / Kafka / RocketMQ）<b>并行抢占 CPU 与磁盘</b>，子进程启动被拖慢到 20 秒以上是可能的。<br><b>为什么这属于真缺陷而不只是「重试一下就好」</b>：① <b>偶发失败本身就是缺陷</b> —— 它会让 CI 变成「时绿时红」，而每次红灯的原因都指向「并发实现有死锁」，把<b>与死锁毫无关系的负载波动</b>伪装成严重问题；② 失败信息（死锁断言）<b>具有误导性</b>，会让排查从「为什么会死锁」走向错误方向。<br><b>已修</b>：① 读取上限放宽到 120 秒 —— 死锁的表现是<b>永不返回</b>，判定它并不需要「快」；② 外层等待窗口<b>严格宽于</b>调用器自身的超时（原实现两者相等），否则外层会抢在内层收尾完成前把一次<b>正常的超时返回</b>误判成死锁 —— 调用器在超时时还要终止子进程并组装结果，这段时间必须被算在内；③ 两者之间的差额独立为「宽限」常量，使这层时序关系在代码里<b>显式可读</b>，而不是靠两个数字恰好不相等 |
| **执行单元的超期恢复尚无后台守护进程**（本期已补调度入口） | 恢复能力（分流 / 续跑计划 / 迟到处置）已完整实现并有真实 PostgreSQL 验证。原先<b>没有常驻的定时扫描线程</b> —— 平台不会自己发现「某条调用卡了两小时」。<br><b>已补</b>：{@code RecoveryScanScheduler}（runtime 模块）提供可开关的周期扫描，server 在 {@code agent-platform.recovery-scan.enabled=true} 时装配它，并把每轮发现记入审计中心。<br><b>仍然存在的边界</b>：① 扫描<b>默认关闭</b> —— 后台线程是部署方的显式选择，不是引入依赖的副作用；② 扫描只<b>分流并记审计</b>，<b>不自动重放</b>：重放是否安全取决于外部世界（对方到底收到没有），那是查证器与人的判断；③ 处置器 {@code LateArrivalHandler} 仍需由部署方的调度驱动 |
| **开发审批 REST 接口** | 审批的领域逻辑（{@code ApprovalRequest} / {@code ApprovalGate} / {@code ApprovalStore}）原先<b>只有 Java API</b>，没有人能真的介入 —— 没有入口的审批等于永远停在「待审批」。<br><b>已补</b>：{@code /api/v1/approvals} 提供申请、查询、待审批清单、批准、拒绝五个端点；决定不可逆（并发下的第二个决定返回 409 而不是覆盖）；过期按当前时刻计算，不依赖后台任务改写状态。<br><b>边界</b>：审批通过<b>不等于</b>可以执行两次 —— 门禁回答「这件事该做」，幂等边界回答「只能做一次」，两者独立 |
| **容器集成测试 job 的 Surefire 参数用错**（本期已修） | 手动触发「容器集成测试」时，构建在<b>第一个不含集成测试的模块</b>上就失败了 —— 报错是「No tests matching pattern {@code *IntegrationTest}」，而真正的集成测试<b>一个都还没跑到</b>。根因是参数用错：命令写的是 {@code -DfailIfNoTests=false}，但它管的是「本模块<b>一个测试都没有</b>」，不是「<b>按指定模式筛不出</b>测试」；后者由 {@code -Dsurefire.failIfNoSpecifiedTests=false} 控制。<br><b>为什么此前无人察觉</b>：该 job 由 {@code workflow_dispatch} <b>手动触发</b>，默认的 push 流程不跑它 —— 而它<b>每次触发都必然失败</b>，也就是说这条「发版前跑一次集成测试」的路径<b>从未真正可用过</b>。<br><b>为什么这不只是「参数写错」</b>：它让整条集成测试链路<b>形同虚设</b> —— Kafka / RocketMQ / pgvector 三个真实 broker 的契约验证，是这套容器适配器唯一的<b>生产形态证据</b>；跑不到它们，这些适配器就只被本地开发机上的同款容器验证过，CI 上<b>从无记录</b>。<br><b>已修</b>：改用 {@code -Dsurefire.failIfNoSpecifiedTests=false}，并<b>本地按同一条命令跑通整个反应堆</b>确认集成测试确实被执行（而非被静默跳过） |
| **RocketMQ 消费位点的定位时机引入竞态**（本期已修） | {@code RocketMqMessageBus} 原先的取消息流程是「<b>先拉一次</b>（建立连接）、把取回的消息<b>丢弃</b>、再<b>定位</b>、再重拉」。这个设计的前提假设是「{@code seek} 是纯本地操作，不与 broker 通信」—— <b>这个假设是错的</b>。反编译 {@code DefaultLitePullConsumerImpl.seek} 可见：它会<b>向 broker 查询该队列的最小与最大位点</b>来校验目标位点，并且<b>中断正在进行的拉取任务</b>、以新位点重新拉起。于是「先拉取、再定位」构成一次竞态：<b>被中断的拉取任务可能已经把消息取走</b>，而那次拉取的结果又被丢弃 —— 消息就此丢失，症状是「消息发出去了却读不到」。<br><b>为什么它时隐时现</b>：取决于「中断」与「拉取完成」的先后顺序，因此本地与 CI 上都是<b>偶发</b>失败，且失败原因指向「消息没发出去」，与真正的问题（消息被取走后丢弃）完全不像，排查方向会被带偏。<br><b>为什么这类缺陷特别难查</b>：它<b>只在真实 broker 上才现形</b> —— 文件型与内存型实现没有「拉取任务」与「位点」的概念，契约套件在它们身上永远通过；只有容器集成测试能触发它，而集成测试此前又因上面那个 Surefire 参数缺陷<b>从未真正跑过</b> —— 两个缺陷叠加，把一个真实的消息丢失缺陷<b>完全遮蔽</b>了。<br><b>已修</b>：改为「<b>分配完立刻定位、然后正常拉取</b>」—— 与 Kafka 侧的做法一致（那边是 assign 之后立刻 seek，然后正常 poll）。定位发生在<b>任何拉取之前</b>，位点从一开始就是对的，<b>根本不存在需要丢弃的那一批</b>；被丢弃的第一批机制随之删除。同时修正了代码里「{@code seek} 是纯本地操作」这一<b>错误注释</b> —— 它正是错误设计的来源，留着会让后来的人照着它再造一次同样的竞态 |
| **心智状态的专用小模型训练**（本期不做） | **结论**：意图推理（{@code memory.intent} 端口）当前使用<b>通用大模型</b>实现（{@code memory.intent.llm}），不做专用小模型的 SFT / RL 训练。<br><b>为什么</b>：专用小模型需要<b>训练管线 + GPU 算力 + 标注数据集</b>三项基础设施，本期均不具备；而在无训练条件时产出「专用模型」，只会得到一个数据来源不明的模型 —— 它看起来更像那回事，实际不可解释、不可复现。<br><b>影响</b>：情境化运用效果达不到论文报告的 **59.0%**（去掉主动回忆会掉到 29.7%，与主流方案持平）—— 也就是说，<b>「先想再搜」的结构收益已落地，但模型侧的额外收益尚未兑现</b>。需用消融监控持续观测效果退化，不能凭「架构对了」就认为效果达标。<br><b>缓解</b>：{@code IntentReasoningPort} 已为专用小模型<b>留出实现位</b> —— 训练完成后新增一个实现标识即可接入，契约层、装配层、调用方零改动。训练作为<b>独立后续变更</b>立项 |
| **两套记忆契约并存**（本期不统一） | **结论**：`voice-companion` 与 `agent-platform` 各有一套记忆契约，本期<b>未统一</b>。<br><b>为什么</b>：平台构件<b>未发布到公共仓库</b> —— 跨仓库依赖在 clone 场景下<b>不可解析</b>（克隆 `voice-companion` 的人拿不到 `agent-platform` 的构件，依赖它的代码路径直接断）。这不是「懒得统一」，是<b>物理上做不到</b>。<br><b>影响</b>：心智状态契约需在<b>两边各写一份实现</b>（字段、维度、置信度区间、幂等语义），字段一致性靠<b>契约对齐文档 + 双向一致性测试</b>守住 —— 底座侧由 {@code MindStateContractAlignmentTest} 校验「文档 = 底座契约」，应用侧由对应测试校验「文档 = 应用契约」。<b>文档是唯一的同步点</b>，改契约必须先改文档，否则守护测试立刻失败。<br><b>收敛路径</b>：待平台构件发布到公共仓库后，作为<b>独立变更</b>执行 —— 应用侧改为依赖平台契约，删除自有实现。收敛决策与路径已记录在应用侧的 ADR |

---

## 附：本期**已完整交付**的能力（避免误解）

以下能力**不在**限制清单里，因为本期确实交付了：

- ✅ 17 组端口契约（`spi` / `spec` 层零厂商 SDK，由 Enforcer + 字节码扫描双重守护）
- ✅ 每组端口的生产实现与降级实现，通过统一的契约测试套件验证
- ✅ 端口到实现的注册表解析、优先级选择、装配快照与降级可见性
- ✅ 智能问数完整链路：意图识别 → 澄清 → 语义解析 → SQL 生成 → 只读护栏 → 置信度标注 → 溯源
- ✅ BI 本体的四要素定义、四类特有校验规则、反向抽取路径
- ✅ 一键启动编排、演示数据（含口径自检）、健康检查脚本、数据重置脚本
- ✅ 17 层逐层讲解、二次开发指南、12 篇 ADR
- ✅ Agent 执行单元：幂等调用边界、副作用安全（未知不重放、查证三态）、事务性发件箱、断点续跑与终态不可逆、可观测性（默认脱敏）、人工审批门禁
- ✅ 执行单元的运行期接线：执行单元端口装配、可开关的恢复扫描调度（默认关闭、不自动重放）、人工审批 REST 接口、执行度量指标出口、失败调用导出为评估样本、提示词版本标识（内容仍归配置中心）

---

## 九、Nacos / Higress 真实集群 —— Nacos 3.2.4 与 Higress 2.2.8 存量 REST→MCP 全链路已实服验证

| 项 | 说明 |
|---|---|
| **状态** | 🟢 存量 REST→MCP 全链路已实服跑通（2026-12-26 `FULL_CHAIN_OK`，证据与可复跑资产见 `deploy/higress/verify/`）；Nacos 3.2.4 已对真实服务（standalone + MySQL 8.0）联调通过（含独立验证程序全链路，复跑 `ALL_LIVE_OK`）；Nacos 2.4.3 + MySQL 8.0 兼容基线已实服验证（命名空间/配置 CRUD/服务注册发现/心跳/注销/重启持久化）；全量 `mvn test -o` 15/15 模块通过（1804 用例，0 失败/0 跳过）；Higress 2.2.8 all-in-one（`latest` 标签镜像经 jar 内 `higress-console.build.version=2.2.8` 核实，已重打 `2.2.8` 别名标签，同镜像 ID 不占双份空间），`McpBridge`（`networking.higress.io/v1`）创建/回读/列表/删除实测通过（重启后复验通过），`key-auth`/`request-block` 插件级拒绝生效已实服验证。镜像数据盘在 F 盘（`DataFolder=F:\DockerData`，`docker_data.vhdx` 约 30.9GB），C 盘仅 0.16GB 壳文件 |
| **已具备** | `config.mcp-registry`（`McpRegistryPort`）：幂等注册/注销、名+版本查找、目录发现、Schema 契约层校验、降级显式声明；生产实现 `HttpMcpRegistryAdapter` 对齐 Nacos 3.2.4 管理面 OpenAPI `/v3/admin/ai/mcp`（无厂商 SDK，ADR-0006）：`serverSpecification`/`toolSpecification`/`endpointSpecification` 为 JSON 字符串、协议 `mcp-streamable`、端点 `REF`、`capabilities=["TOOL"]`、工具参数转 `inputSchema`、平台字段保留在 `toolSpec.extensions`；同名同版本重注册 `POST` 返回 409（`code=20005`）时自动改走 `PUT` + `overrideExisting=true` 并保留首次 `registeredAt`；注销不存在返回 404（`code=50000`）按幂等成功处理；`discoverTools()` 从服务器详情 `toolSpec` 展开（9080 `/v0/servers` 不含完整工具 Schema）；默认请求超时按实服冷启动/首写窗口从 5s 调整为 15s；`deploy/nacos/`、`deploy/higress/` 部署样例承载桥接/双路径/五级流控/八维安全 |
| **未具备** | 熔断（错误率/并发/超时熔断）与重试幂等键（`Idempotency-Key`）的插件级实服压测：Higress 2.2.8 内置 46 类插件中无熔断/重试 WasmPlugin，本轮创建的 `EnvoyFilter`（`envoy.filters.http.circuit_breaker` `typed_per_filter_config`）与 Ingress 注解均被 apiserver 接受（201/200）但无数据面生效证据，不能声称已验证；`deploy/higress/mcp-bridge.yaml` 的 `trafficGovernance.circuitBreaker`/`retry` 仍为平台侧映射样例。五级流控（`x-api-key`/`x-tenant-id`/`x-agent-id`/`x-user-id`/`x-tool-name`）与 `ext-auth` 按工具名收敛的 HITL 已实服压测通过，详见九-A/九-C。Nacos 3.2.4 多副本 JRaft 选主与 CP 写入仍未通过（双副本 `MODE=cluster` + MySQL 8 已启动且 `/v3/admin/ai/mcp` 在两节点读到同一目录，但 `cluster.conf` 混入容器短主机名导致 `Peer id not found` / `Fail to get leader`，三副本在 8.25GB 宿主机上触发 Docker 引擎 500 重启；单机单 IP 多进程还受 gRPC/JRaft 端口偏移冲突约束，详见九-B）。`deploy/higress/mcp-bridge.yaml` 仍是平台侧映射样例而非可直接 apply 的 CR，实服配置以 `deploy/higress/verify/` 为准（REST→MCP 工具生成走控制台 OpenAPI 转换 `/app/tools/mcp/openapiToMcpserver.sh`） |
| **原因** | 五级流控与 HITL 工具级收敛已补齐并实测（2026-12-28）；熔断与重试幂等键在 Higress 2.2.8 上未找到可验证的原生插件/CRD 落地形态，须保留为样例，不能把「配置被 API 接受」当成「数据面生效」。Nacos 集群侧已实测端口偏移算法与容器网络隔离的必要性，JRaft 选主需在固定 hostname、`cluster.conf` 与 `NACOS_SERVERS` 完全一致且内存 ≥16GB 的机器上复验；Nacos 侧运行前置条件（JDK 21 `--add-opens` 三项、MySQL JDBC `allowPublicKeyRetrieval=true`、`socketTimeout=60000`、`nacos.ai.mcp.registry.enabled=true`）见 `docs/article-nacos-higress-comparison.md` 验证证据 |
| **已实服验证全链路** | `deploy/higress/verify/`：最小订单 REST 服务（`172.28.0.2:18082`，零 MCP 改造）→ OpenAPI 3.0.3 官方转换器生成 `query_order`/`cancel_order` → Higress 2.2.8 `McpBridge` + `/mcp-servers/order-service` Ingress + `mcp-server` WasmPlugin 2.0.3 + `golang-filter-mcp-session`（Redis `172.28.0.10:6379` 存会话）→ `key-auth` 401 拒绝无 key、带 `x-api-key: demo-secret-key` 通过 → `initialize`/`notifications/initialized`/`tools/list`/`tools/call` → Nacos 3.2.4 `/v3/admin/ai/mcp` 登记并发现两工具、`FULL_CHAIN_OK`；2026-12-28 在同一实服上追加五级维度限流（`cluster-key-rate-limit` 2.0.5）与按工具名收敛的 HITL（`ext-auth` 2.0.5 body-aware 回调），均复跑通过 |
| **后续动作** | 在具备熔断/重试插件（或业务侧实现）的环境补齐熔断与稳定 `Idempotency-Key` 重试的实服压测；在固定 hostname 且内存 ≥16GB 的环境复验 Nacos 3.2.4 JRaft 选主与 CP 写入。平台契约与业务代码零改动（只调 adapter 与部署清单） |

### 九-A、Higress 2.2.8 限流与 HITL 审批回调插件级实测（2026-12-26）

| 项 | 实测事实 |
|---|---|
| `key-rate-limit` 2.0.1 | `mcp-key-rate-limit.internal`（`phase=AUTHN`、`priority=320`、`url=http://localhost:8002/plugins/key-rate-limit/2.0.1/plugin.wasm`），`limit_by_header=x-api-key`、`limit_keys=[{key: demo-secret-key, query_per_second: 3}]`，令牌桶 `proxy_set_tick_period_milliseconds(500)` 补充；资产 `deploy/higress/verify/key-rate-limit-wasmplugin.json`。 |
| 突发压测结果 | `verify-rate-limit.py` 建真实 MCP SSE 会话后 6 线程发 12 个 `tools/list` POST（带 `x-api-key`），为隔离 HITL 把审批服务切 `mode=allow`，结果 `BURST {200: 3, 429: 9} elapsed=0.047s` → `RATE_LIMIT_429_OK`；网关日志 `response_code=429`、`response_code_details=via_wasm::higress-system.mcp-key-rate-limit.internal::Too_many_requests`；响应体 `rate_limited`。 |
| `ext-auth` 2.0.5 HITL | `hitl-ext-auth.internal`（`phase=AUTHN`、`priority=350`、`endpoint_mode=forward_auth` → `approval-service.static:18083/api/v1/approvals/check`）；审批服务 `hitl-approval-service.py` 按 `X-Forwarded-Uri`/`X-Mcp-Tool`/`X-Approval-Token` 判高风险 `cancel_order`，支持 `deny`/`token`/`allow` 三模式。 |
| 审批契约隔离探针 | `probe-approval-contract.py`（独立端口 18084）：`mode=deny` → `403` + `X-HITL-Reason: approval_denied`；`mode=token` 无令牌 → `403` + `approval_required`；带 `x-approval-token: demo-approved-token` → `200 {"allowed": true, "decision": "allow"}`。 |
| MCP 端到端 HITL | `mode=token` 不带令牌：`initialize`/`tools/list`/`query_order`/`cancel_order` 均 `403 {"allowed": false, "decision": "deny"}`，日志 `via_wasm::higress-system.hitl-ext-auth.internal::ext-auth.unauthorized`；带令牌：同会话全部 200（`cancel_order` 到达后端 `upstream_host=127.0.0.1:18082` 并返回业务参数校验响应），日志 `via_upstream`。 |
| **九-A 原「待收敛的边界」已关闭** | 2026-12-28 已按工具名收敛：`ext-auth` 2.0.5 `match_rule_headers` 只支持 `{name, exists}` 存在性判断（GitHub `e41d82d2` `config/config.go:parseHeaderConditions` 实查，不支持 exact/regex 值匹配），故 `match_list` 设为 `blacklist` + `match_rule_path=/mcp-servers/order-service`（prefix）+ `match_rule_method=[POST]` + `match_rule_headers=[{name: x-approval-token, exists: false}]` + `with_request_body: true`；审批回调 `hitl-approval-service.py` 直接解析 JSON-RPC body `params.name`。`headers_to_add.x-mcp-tool` 设为空字符串（非空会把所有请求的工具名写死，反而破坏按工具分流）。实测 `tools/list 200`、`query_order 200 (PAID)`、`cancel_order` 无令牌 `403 {"allowed": false, "decision": "deny"}`、带 `x-approval-token: demo-approved-token` `200` → `HITL_TOOL_CONVERGENCE_OK`（资产 `verify-hitl-convergence.py`）。另：本轮未验证 `ai-token-ratelimit`/`ai-quota`/熔断/重试幂等键的插件级行为。 |

### 九-C、五级流控与按工具名收敛 HITL 实服压测（2026-12-28）

| 项 | 实测事实 |
|---|---|
| 集群级五维限流插件 | `mcp-cluster-five-dim-rate-limit.internal`（`cluster-key-rate-limit` 2.0.5，`phase=AUTHN`、`priority=330`、`failStrategy=FAIL_OPEN`、`failure_mode=fail_open`）。`rule_name=mcp-five-dim-v1`、`redis.service_name=redis.static`（McpBridge 静态条目 `172.28.0.10:6379` + `/` Ingress 指向 `redis.static:80`），`rule_items` 5 条：`x-api-key=demo-secret-key` 50 QPS、`x-tenant-id=tenant-t100` 2 QPS、`x-agent-id=agent-alpha` 2 QPS、`x-user-id=user-u100` 2 QPS、`x-tool-name=cancel_order` 2 QPS。`rule_items` 语义为 all-match OR 叠加（任一命中即拒绝），最多 10 条。 |
| Redis 接入踩坑 | 直接写 `redis.service_name=mcp-verify-redis.static` + `service_port=6379` 时 Envoy wasm host 报 `redis call failed: error status returned by host: bad argument`（`fail_closed` 下 503）；改为文档推荐形态 `redis.static`（McpBridge `type=static` + Ingress `higress.io/destination: redis.static:80`）后恢复正常（429 响应头 `response_code_details=via_wasm::higress-system.mcp-cluster-five-dim-rate-limit.internal::cluster-key-rate-limit.rejected`，零 503）。 |
| 五维突发压测 | `verify-five-dim-rate-limit.py`：真实 MCP SSE 会话，每维 4 线程并发 8 个 `tools/list` POST，维度间间隔 1.1s 让令牌桶回填；审批服务切 `mode=allow` 以隔离 HITL。结果：`tenant-t100 {200:2, 429:6}`、`tenant-t200 {200:8}`、`agent-alpha {200:2, 429:6}`、`agent-beta {200:8}`、`user-u100 {200:2, 429:6}`、`user-u200 {200:8}`、`cancel_order {200:2, 429:6}`、`query_order {200:8}` → `FIVE_DIM_RATE_LIMIT_OK`。 |
| 与此前单维插件的对比 | 先前分别安装 `key-rate-limit` 2.0.1 独立插件（`mcp-dimension-rate-limit.internal`、`mcp-x-user-id-rate-limit.internal`、`mcp-x-tool-name-rate-limit.internal` 等）也能得到同样的 2 QPS 拒绝，但每个维度占用一个 WasmPlugin；改为 `cluster-key-rate-limit` 单插件 5 条 `rule_items` 后统一计数、集中管理，且支持跨网关实例共享 Redis 计数。 |
| 熔断与重试幂等键 | Higress 2.2.8 插件目录 `/usr/share/nginx/html/plugins/` 共 46 类，**没有熔断或重试 WasmPlugin**，apiserver 也无独立 `circuit-breaker`/`retry` CRD。尝试通过 `networking.istio.io/v1alpha3 EnvoyFilter` 注入 `envoy.filters.http.circuit_breaker`（`max_retries=0`、`per_host_thresholds.max_requests=2`）与 Ingress 注解 `higress.io/upstream-circuit-breaker` 均被接受（201/200），但压测结果 `CB_ENV {200:2, 429:6}` 中 429 全部来自限流插件，无熔断计数或 503 证据，故**不判定为已验证**。稳定 `Idempotency-Key` 由平台侧 `ToolCallRecord.idempotencyKey` 保证（见 `GLOSSARY.md` / `ADR-0012`），网关侧未做重放幂等键压测。 |

### 九-B、Nacos 3.2.4 多副本集群模式与端口偏移实测（2026-12-26/27，2026-12-28 复核仍未通过）

| 项 | 实测事实 |
|---|---|
| 端口偏移公式（反编译 3.2.4 jar） | `BaseRpcServer` / `GrpcSdkServer` / `GrpcClusterServer` / `MemberUtil`：主 HTTP `nacos.server.main.port`（8848）、客户端 SDK gRPC `+1000`（9848）、集群 gRPC `+1001`（9849）、JRaft `calculateRaftPort(member)=member.getPort()-1000`（7848）。 |
| 单 IP 多进程冲突 | 在 `192.168.10.11` 上以 `8848`/`8849`/`8850` 启动 3 个进程：节点 1 绑定 `9849`（集群 gRPC），节点 2 计算 `8849+1000=9849` 同样绑定 `0.0.0.0:9849`，实测 `java.net.BindException: Address already in use: bind`。单机多实例需主端口按 ≥2 步进（`8848`/`8850`/`8852`）并显式指定 `?raft_port=`，或通过容器网络命名空间隔离。 |
| 容器双副本已验证 | `nacos32-cluster-1`/`2`（`MODE=cluster`、`PREFER_HOST_MODE=hostname`、`SPRING_DATASOURCE_PLATFORM=mysql` → `nacos-mysql:nacos32fresh`，宿主 `18848`/`18849`）均启动 Tomcat 8848；在**两个节点**请求 `/nacos/v3/admin/ai/mcp?mcpName=order-service` 均返回 `code=0` 且 `toolSpec.tools=[query_order, cancel_order]`（MySQL 共享目录 AP 读一致）。 |
| **JRaft 选主与 CP 写入未通过（2026-12-28 两次复核：仍未通过，未宣称完成）** | `cluster.conf` 自动追加容器短主机名（`41ec79e48f07:8848`、`3eba10775a56:8848`）与 `NACOS_SERVERS` 的 hostname 条目并存，`alipay-jraft.log` 报 `Peer id not found` / `PreVote ... ENOENT`，`protocol-raft.log` 报 `Fail to get leader of group ...`；3 副本在 8.25GB 物理内存宿主机（WMI `TotalVisibleMemorySize=8253672 KB`、`TotalPhysicalMemory=8451760128 B`，MySQL + Higress 同时在跑，Docker 29.5.2）上导致 Docker 引擎 500 与 WSL 重启。**2026-12-28 二次复验**改用固定 `--hostname nacos-jraft-1/2/3` + `PREFER_HOST_MODE=hostname` + `NACOS_SERVERS`/`cluster.conf` 完全一致（独立 bridge 网络、MySQL 8 共享 `nacos32fresh`、每节点 `JVM_XMX=512m`），在 JRaft 选主完成前仍触发 Docker 引擎 500（宿主机空闲内存 361MB、vmmem 2.7GB），说明固定 hostname 已排除配置不一致因素，**内存不足是当前硬阻塞**。9-A/九-C 的 Higress 实服验证**不代表** Nacos 集群 JRaft 验证完成；需在 ≥16GB 内存环境复验。 |
| 迁移前置条件（踩坑记录） | 复用已有 `nacos32fresh` 库时，`ConfigMigrateService` 依赖 `tenant_info` 中存在 `public` 租户，否则报 `[migrate] config_info namespace migrate pre check failed`；补齐 `tenant_info` 后又因旧的无 `tenant_id` 配置行被重复迁移到 `public` 触发 `[migrate] config_info namespace migrate insert failed`，清理 `tenant_id IS NULL OR tenant_id=''` 的旧行后启动恢复。新建空库无此问题。 |
