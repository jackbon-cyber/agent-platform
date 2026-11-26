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
| **已具备** | `SemanticMemoryStorePort` / `KnowledgeRetrieverPort` / `KnowledgeIndexerPort` 契约已定义；`PgVectorSemanticMemoryAdapter`、`PgVectorKnowledgeAdapter` 等 pgvector 实现已交付并通过契约测试 |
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
| **消息总线在运行期尚未接入装配** | `MessageBusPort` 的四个实现（内存 / 文件 / Kafka / RocketMQ）都通过同一份 `MessageBusContract` 断言，且已被登记进契约验证清单与装配期门禁；但 `agent-platform-core` 与 `agent-platform-server` 的<b>主源码中没有消息总线的装配点</b>，实现未被任何生产路径实例化。因此 Docker Compose 里的 `BI_MESSAGE_BUS_TYPE` 等四个环境变量目前<b>没有读取点</b>，「换消息队列只改 adapter」这件事目前只兑现到<b>契约层与适配层</b>，尚未到装配层 |
| **端口实现到能力侧的桥接已接入装配主路径**（本期已修） | 端口解析原先只回答「选了谁」，<b>没有回答「接到了哪里」</b> —— 解析出的实现与能力实际使用的实现是两个东西，症状是「部署配置选了 pgvector，能力侧却还在用本地词形检索」，而配置与代码看起来都对，排查方向被彻底引偏。<br><b>已修</b>：① 新增能力侧落点集合（{@code CapabilitySideTargets}）与绑定上下文（{@code DefaultPortBindingContext}），让装配期创建出来的能力侧注册表<b>够得着</b>；② 新增 {@code CapabilityPortBinderRegistry} 与 5 个绑定器（知识检索 / 语义记忆 / MCP 工具调用 / 威胁扫描 / 模型供给），把解析结果接到能力侧注册表；③ 绑定必须发生在能力 {@code apply} <b>之前</b> —— 能力 apply 时已按配置解析出生效后端，绑定晚于 apply 就接不上；④ 绑定结果经 {@code PortBindingRecord} 写进装配快照的 {@code portBindings} 段。<br><b>因此现在可用</b>：部署配置选中的检索 / 记忆 / MCP 调用 / 技能扫描实现<b>真的被运行期能力调用到</b>；快照能同时回答「用了哪个实现」与「它进了哪个能力」。<br><b>仍然存在的边界</b>：其余 10 个端口（消息总线 / 配置来源 / 审计出口 / 评测 / 指标 / 意图解析 / 技能执行 / 子智能体执行）在能力层<b>没有落点</b> —— 它们供评测流程、部署编排等非智能体运行期路径使用，不是缺陷 |
| **全量反应堆验证需要足够内存** | 本期的集成测试会真实拉起 Kafka broker、RocketMQ broker 与 PostgreSQL+pgvector 三类容器，每个容器内都是 JVM 或数据库进程；同时还有 surefire 的 fork 进程。在<b>物理内存低于约 8GB</b> 的机器上，全量并发跑 adapter 模块会被 OOM killer 终止，表现为「构建无输出地中断」而非明确的失败信息。**规避方式**：分模块验证（`mvn -pl <模块> test`），或错开时间跑多个容器型集成测试。本机实测：adapter 模块单独跑 381 条用例全绿（0 失败 0 跳过），全量并发时因内存不足被终止 |
| **镜像构建未在受限网络下端到端跑通** | 交付用的两个基础镜像（`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`）在<b>走企业代理的受限网络</b>里无法完成下载：官方源与国内镜像源均表现为「拉取层长时间零进展」，代理会掐断长连接。因此<b>「全新机器上按手册跑通」这条验收尚未在本机实跑闭环</b>。<br><b>已验证到的程度</b>：用探针镜像在 Docker 内实际执行断言，确认了「构建上下文 = 仓库根」「{@code .dockerignore} 生效（编译产物未进上下文）」「两个 Dockerfile 的全部 COPY 源路径可解析」三件事 —— Docker 实测 {@code transferring context: 93.83kB 0.2s done}。<br><b>未验证到的</b>：builder 阶段的 {@code mvn package} 未真实执行过。<br><b>在网络正常的机器上</b>，{@code docker compose build --progress=plain} 应当能直接给出答案 |
| **模型标识的前缀已由平台自动补全**（本期已修） | 框架按 {@code <厂商>:.+} 匹配厂商提供方，而平台原先把 {@code model.model} <b>原样</b>传给框架、{@code model.provider} 从不参与拼接 —— 定义里写 {@code model: gpt-4.1} 会在装配期得到「模型未找到」。<br><b>已修</b>：{@code DefaultCapabilityRegistry.applyIdentity} 现在按 {@code model.provider} 自动补前缀（{@code openai} + {@code gpt-4.1} → {@code openai:gpt-4.1}），已带前缀时原样使用、不重复拼接，{@code provider} 为空时也不猜厂商。<br>配套改动的测试替身（{@code TestModel} / {@code RuntimeTestModel} / {@code E2eTestModel}）也改为<b>带前缀注册</b> —— 替身必须与生产真实走的路径同形态，否则测试验证的不是生产行为 |
| **平台自有的模型实现已接到智能体执行路径**（本期已修） | 平台在 {@code model.provider} 端口下有<b>生产实现</b>（{@code HttpModelProvider}）与<b>降级实现</b>（{@code FixedResponseModelProvider}），二者都实现平台自己的 {@code ModelProviderPort}；{@code AiGatewayPort} 的降级链编排（{@code AiGatewayAdapter}）也已完成并通过契约测试。<br><b>已修</b>：新增 {@code PlatformModelBridge}（框架侧 {@code Model} → 平台侧 {@code AiGatewayPort}）与 {@code ModelBridgeRegistrar}（发布进框架 {@code ModelRegistry}），由 {@code ModelAssemblyWiring} 在<b>装配期</b>决定是否发布。<br><b>因此现在可用</b>：① 平台 {@code HttpModelProvider} 的可配置 base URL / {@code Authorization} 头 / token 用量统计<b>生效</b>；② 平台<b>降级模型生效</b> —— 模型服务不可用时返回降级响应而非直接失败；③ 降级链编排<b>落在执行路径上</b>。<br><b>仍未闭环的一点</b>：框架侧的创建期上下文（{@code apiKey} / {@code baseUrl}）目前是<b>折叠进请求选项</b>传给平台侧提供方，而不是走平台端口契约的独立字段 —— 端口契约本身未变 |
| **MCP STDIO 启动命令的引号处理**（本期已修） | {@code StdioMcpClient} 原先按空白切分启动命令，<b>不识别引号</b> —— 而配置侧按 shell 惯例用引号包裹可执行文件路径（路径含空格时必需）。结果是引号残留在参数里，进程启动时把 {@code "C:\Program"} 当成可执行文件，报「No such file or directory」。<br><b>为什么本地不易暴露</b>：多数 Linux 环境的 JDK 路径不含空格，切分结果恰好正确；<b>Windows 的 {@code C:\Program Files\...} 必然触发</b>。<br><b>已修</b>：{@code parseCommand} 改为支持双引号 / 单引号包裹，引号内的空白不切分，引号可与无引号片段拼接。并补了守护用例 —— 用<b>必含空格</b>的临时目录构造场景，让「引号处理」成为被显式断言的行为，而不是环境的巧合 |
| **RocketMQ 首次发布的路由未就绪**（本期已修） | RocketMQ 的主题由首次投递消息时自动创建，但「broker 上已有主题」与「名称服务器上已有该主题的路由」<b>不是同一时刻</b> —— 路由要等名称服务器与 broker 的周期同步才会出现。此时直接发送，broker 找不到目标队列，返回「No route info of this topic」，消息<b>直接丢失</b>（不是延迟）。<br><b>为什么本地不易暴露</b>：订阅路径本来就有路由重试，发布路径没有 —— 因此只有<b>每个新主题的第一条消息</b>会撞上这个窗口；同一批容器里前面的用例若已建好同名主题，后续用例就侥幸通过。<br><b>已修</b>：发布路径新增 {@code sendWithRouteWait} —— 识别「路由未就绪」后按间隔重试直到超时窗口；<b>broker 明确拒绝消息（{@code MQBrokerException}）时直接上抛</b>，不做无谓重试（否则真实故障会被重试掩盖） |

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
