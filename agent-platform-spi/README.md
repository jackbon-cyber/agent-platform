# agent-platform-spi

能力装配的**契约层**：定义能力（capability）如何被描述、注册、装配与审计。

## 模块职责与边界

本模块只定义**接口与契约**，不提供任何实现。

- **零框架依赖**：不依赖 `io.agentscope:*`，也不依赖 Spring / 数据库 / 向量库等任何技术栈。
  SPI 层的硬规则是：契约签名、返回类型与异常类型中**禁止出现具体实现的技术栈类型**
  —— 数据库/驱动类型（`java.sql.*`、`org.postgresql.*`）、向量库类型、容器编排 API 类型、
  记忆框架客户端类型、检索服务 SDK 类型。
  原因是能力实现可替换：换一个向量库 / 记忆框架 / 检索服务时，不应改动契约与调用方。
- **不包含实现**：框架的实际封装放在 `agent-platform-adapter`（唯一允许引用
  `io.agentscope.harness:*` 的模块）；能力装配的运行时逻辑放在 `agent-platform-core`。
- **不提供擦除访问器**：`AgentBuilder` 只声明 `name` / `sysPrompt` / `model` / `tool`
  四个纯行为方法，**不提供任何返回框架对象或 `Object` 的访问器**。
  框架构建器由 adapter 在其包内经 `instanceof` + 包级访问器自行取得。
  理由：SPI 上开一道吐框架句柄的门，就等于让下游模块可以绕过适配层直接操作框架对象，
  隔离层将从「类型系统保证」退化为「约定保证」。
- **依赖 `agent-platform-spec`**：`CapabilityContext.spec()` 返回 `AgentSpec`，
  两者同为最底层模块，均零框架依赖。

## 对外暴露的类型清单

| 类型 | 职责 |
|---|---|
| `AgentCapability` | 能力契约：能力标识、依赖的前置能力、互斥能力、装配前校验与装配动作 |
| `AgentBuilder` | 智能体构建门面：设置名称、系统提示词、模型与工具；由 adapter 层提供框架实现 |
| `CapabilityRegistry` | 能力注册表：注册能力实现，按声明装配出 `CapabilityAssembly` |
| `CapabilityAssembly` | 一次装配的结果：装配进来的能力列表、最终的 `AgentBuilder` 与本次收集到的提示词片段 |
| `CapabilityContext` | 装配上下文：当前 `AgentSpec`、租户标识、审计出口、快照存储通道、提示词片段贡献入口、按能力派生子上下文 |
| `CapabilityConfig` | 能力配置契约：以 `Map<String, Object>` 承载该能力的差异化配置 |
| `CapabilityAudit` | 审计出口：记录装配与运行期的动作明细 |
| `spi.prompt.PromptPriority` | 提示词片段优先级枚举：固定序号，决定合成顺序（契约） |
| `spi.prompt.PromptFragment` | 提示词片段：能力贡献的一段提示词内容与它的优先级 |
| `spi.audit.AssemblySnapshot` | 装配审计快照：一次成功装配的留痕（智能体标识、定义版本、已启用能力、生效模型、超时设定、装配时间戳） |
| `spi.audit.AssemblyFailure` | 装配失败记录：装配期校验未通过的原因与时间戳 |
| `spi.audit.AssemblySnapshotStore` | 装配快照的持久化与查询通道 |
| `spi.memory.MemoryScope` | 记忆作用域：租户标识 + 归属主体标识（两个维度，缺一不可） |
| `spi.memory.ScopeResolver` | 作用域解析器：存储实现据此取得「当前作用域」，是强制作用域过滤的入口 |
| `spi.memory.LongTermStore` | 长期记忆存储契约：写入、检索、遗忘、归并、归档查询（签名不含 tenantId / ownerKey） |
| `spi.memory.MemoryRecord` | 长期记忆记录：标识、归属信息、内容、权重、创建时间 |
| `spi.memory.EpisodicStore` | 情景记忆存储契约：追加、召回、列出、归档、归档查询（签名不含 tenantId / ownerKey） |
| `spi.memory.Episode` | 情景记忆记录：标识、归属信息、内容、原始权重、发生时间、归档标记 |
| `spi.memory.InMemoryLongTermStore` | 长期记忆的内存态参考实现（契约语义的承载者，始终执行） |
| `spi.memory.InMemoryEpisodicStore` | 情景记忆的内存态参考实现（契约语义的承载者，始终执行） |
| `spi.memory.EmbeddingStrategy` | 嵌入策略：把文本编码为固定维度向量（`String → float[]`，零技术栈） |
| `spi.memory.LexicalBagEmbeddingStrategy` | 默认嵌入策略：词形计数袋（**非语义嵌入**，仅用于验证 SQL 与索引路径） |
| `spi.knowledge.KnowledgeProvider` | 知识检索后端契约：标识、可用性判定、入库、检索、列举生效来源标识 |
| `spi.knowledge.KnowledgeDocument` | 知识文档：来源标识、内容、元数据（来源标识可回溯） |
| `spi.knowledge.InMemoryKnowledgeProvider` | 知识检索的内存态参考实现（契约语义的承载者，始终执行） |
| `spi.knowledge.SemanticRetrievalExtension` | 语义检索扩展契约：标识、可用性判定、语义检索（**本期只提供接入契约**，不实现本体语义检索算法；签名零检索 SDK / 本体框架类型） |
| `spi.sandbox.SandboxBackend` | 沙箱后端契约：标识、可用性判定、创建、执行、回收、列举文件、读文件、投递产物 |
| `spi.sandbox.SandboxPolicy` | 沙箱策略：资源上限、空闲回收时长、隔离模式、镜像白名单、租约等待策略、产物投递目标（**不含后端标识**） |
| `spi.sandbox.SandboxIsolationKey` | 沙箱隔离标识：会话维度 + 沙箱维度（两个维度缺一不可） |
| `spi.sandbox.SandboxInstance` | 沙箱实例描述：隔离标识、镜像、后端标识 |
| `spi.sandbox.SandboxExecution` | 沙箱内一次执行的结果：退出码、输出、是否超时 |
| `spi.sandbox.ArtifactDelivery` | 产物投递记录：产物标识、**来源会话与来源沙箱**、文件路径、投递目标、投递时间 |
| `spi.skill.SkillRepository` | 技能来源契约：来源标识、加载技能列表（签名不含 Git 客户端 / JDBC / HTTP SDK 类型） |
| `spi.skill.SkillDescriptor` | 技能资源：技能标识、**名称**、**描述**、内容、来源标识（名称与描述是必填 —— 模型据此理解技能） |
| `spi.skill.SkillCandidate` | 候选技能：技能描述 + 治理状态（待扫描 / 扫描未通过 / 待审批 / 已批准 / 已拒绝） |
| `spi.skill.SkillCandidateStatus` | 候选技能的治理状态枚举；**只有「已批准」可晋升** |
| `spi.skill.SkillScanner` | 安全扫描器契约：扫描器标识、可用性判定、执行扫描 |
| `spi.skill.SkillScanResult` | 安全扫描结论：是否通过、结论文本、扫描器标识 |
| `spi.skill.SkillApproval` | 人工审批记录：**审批人**、审批结论、**审批时间**、备注 |
| `spi.skill.SkillPromotion` | 晋升记录：技能标识、**来源**、状态、**扫描结论**、**审批记录**、**晋升时间** |
| `spi.skill.SkillLoadFailure` | 来源加载失败记录：失败的来源标识与可定位原因 |
| `spi.skill.SkillUsage` | 技能使用统计：**调用次数**与**最近使用时间** |
| `spi.mcp.McpTransport` | MCP 传输方式枚举：`STREAMABLE_HTTP` / `SSE` / `STDIO`（取值与 schema 逐字一致） |
| `spi.mcp.McpServerSpec` | 外部 MCP 服务器声明：名称、地址或启动命令、传输方式、是否必需、命名空间、环境变量、请求头、超时与初始化超时 |
| `spi.mcp.McpClient` | MCP 客户端契约：连接、列举工具、调用工具、关闭（**签名零 MCP SDK / HTTP / 进程类型**） |
| `spi.mcp.McpClientFactory` | MCP 客户端工厂契约：按传输方式产出客户端、列出支持的传输方式 |
| `spi.mcp.McpToolDescriptor` | MCP 工具描述：工具标识、原始名称、描述、**带前缀的调用名**、所属服务器 |
| `spi.mcp.McpToolResult` | MCP 工具调用结果：内容、是否失败、所属服务器 |
| `spi.mcp.McpToolInvoker` | MCP 工具调用器契约：调用工具、列举已注册工具（**权限 / 限流 / 审计的唯一入口**） |
| `spi.mcp.McpToolPolicy` | MCP 工具权限策略：默认策略 + 逐工具策略（**复用 `PermissionPolicy` 的同一套词汇**） |
| `spi.mcp.McpAuditRecord` | MCP 调用审计记录：**调用主体**、**工具名**、**参数摘要**、**结果状态**、**时间** |
| `spi.mcp.McpAuditSink` | MCP 调用审计通道：记录 + **按工具名与时间检索** |
| `spi.mcp.InMemoryMcpAuditSink` | MCP 审计的内存态参考实现（契约语义的承载者，始终执行） |
| `spi.mcp.McpRateLimiter` | MCP 按工具限流器契约 + **可区分的限流异常** `McpRateLimitExceededException` |
| `spi.mcp.SlidingWindowMcpRateLimiter` | 滑动窗口限流器（平台侧限流策略的实现，**限流键是工具名**） |
| `spi.mcp.McpServerToolDefinition` | 平台作为 MCP 服务端时对外暴露的工具的参数定义（工具名、描述、JSON Schema 形态的参数定义） |
| `spi.intent.IntentResolverPort` | 意图解析端口（第 4 层）：规则表加载、意图解析、能力声明 |
| `spi.intent.IntentResolution` | 意图解析结果：意图标识、置信度、已填充槽位、缺失槽位、是否兜底 |
| `spi.orchestration.SubAgentExecutorPort` | 子智能体执行端口（第 5 层）：派发、结果回收、取消、能力声明 |
| `spi.orchestration.SubAgentTaskHandle` | 子智能体任务句柄：派发标识与子智能体名称（后续等待与取消的入口） |
| `spi.orchestration.SubAgentExecutionRequest` | 子智能体执行请求：子智能体名称、指令、附加上下文、超时 |
| `spi.orchestration.SubAgentExecutionResult` | 子智能体执行结果：任务标识、输出、是否超时、元数据 |
| `spi.orchestration.SkillExecutionPort` | 技能执行端口（第 6 层）：技能解析、参数绑定、执行、能力声明 |
| `spi.orchestration.SkillExecutionRequest` | 技能执行请求：技能复合标识、调用参数、超时 |
| `spi.orchestration.SkillExecutionResult` | 技能执行结果：技能标识、产出、是否超时、元数据 |
| `spi.orchestration.SkillArgumentBinding` | 技能参数绑定结果：已绑定参数名、缺失参数名 |
| `spi.orchestration.McpToolInvokerPort` | MCP 工具调用端口（第 9 层）：**继承** `spi.mcp.McpToolInvoker`，叠加工具发现、参数校验与超时调用 |

### 记忆契约的两条硬约束

- **作用域过滤由存储层保证**：{@code LongTermStore} / {@code EpisodicStore} 的
  <b>全部方法都不接受</b> {@code tenantId} / {@code ownerKey} 参数。
  作用域由存储实现内部经注入的 {@code ScopeResolver} 取得并强制附加到查询条件。
  若作用域是方法入参，调用方就可能忘记传、传错、或传空 ——
  越权读取不会被系统阻止，只会被「没人传错」这种运气保护。
  契约上<b>没有</b>「按指定主体检索」的方法：想读别的主体的记忆，
  唯一路径是先切换 {@code ScopeResolver} 的当前作用域。
- **衰减与归并不是存储职责**：{@code EpisodicStore} 只负责存取与<b>原始权重</b>。
  衰减（{@code DecayPolicy}）与归并（{@code ConsolidationService}）是 core 的平台策略，
  作用于存储返回的记录。若把衰减写进存储契约，就得要求每个存储实现各自的衰减算法，
  衰减语义会随存储漂移。

### 记忆契约的另两条边界

- **归档可追溯是契约能力**：遗忘与归并都是<b>软删除</b>（记录保留、内容可追溯）。
  若归档查询只是某个具体实现类型的私有方法，面向
  {@code LongTermStore} / {@code EpisodicStore} 编程的调用方就拿不到归档内容，
  「保留」便只剩一句自述。因此两个契约都提供
  {@code archived(int topK)} —— 归档查询<b>同样</b>由存储层强制作用域过滤，
  不接受 {@code tenantId} / {@code ownerKey} 参数。
- **嵌入策略可替换**：{@code EmbeddingStrategy}（{@code String → float[]}，零技术栈）
  把文本编码为向量，由存储实现<b>构造注入</b>。
  默认实现 {@code LexicalBagEmbeddingStrategy} 是<b>词形计数袋</b>——
  <b>非语义嵌入</b>，仅用于验证 pgvector 的 SQL 与索引路径真实可用；
  词形不同但语义相同的内容不会被判为相近。
  接入真实嵌入模型（需外部模型服务）只需替换该策略，
  契约、SQL 与迁移均不变。


### 知识与沙箱契约的四条边界

- **知识库标识是检索的一等参数**：`KnowledgeProvider.retrieve` 接收
  「知识库标识 + 查询文本 + 条数上限」，返回带**来源标识**与元数据的文档集合。
  实现必须保证「返回的文档均属该知识库」与「条数不超过上限」——
  上限在**实现侧**生效，不是调用方自觉截断。
- **重复入库是可识别的更新**：`ingest` 以「同一来源标识覆盖更新」表达重复入库，
  `ingestedSourceIds(knowledgeId)` 暴露当前生效的来源标识集合 ——
  该来源始终只对应一份生效文档，不产生静默重复。
- **隔离标识必须含会话维度**：`SandboxIsolationKey` 把会话标识与沙箱标识并列，
  两者缺一不可。一个会话访问另一个会话的沙箱，
  在**查到实例之前**即被拒绝 —— 不是「读到了但拒绝」，而是根本读不到。
- **会话隔离的判定覆盖链接的真实指向**：契约承诺的是「一个会话 SHALL NOT 访问
  另一个会话的沙箱文件系统」，因此隔离判定**不能只看路径的字面形式** ——
  工作目录内一个段名合法的符号链接可能指向工作目录之外。
  实现侧（adapter）据此把边界判定做成**两层**：**词法层**拦显式路径穿越
  （`../`、绝对路径），**真实路径层**拦隐式链接越界。
  契约层**不感知**链接，也不要求调用方感知 ——
  这是实现细节，但它是「会话隔离」这条承诺能否成立的**前提**。
- **策略对象不含后端标识**：`SandboxPolicy` 刻意**没有** `backend` 字段 ——
  容器化与编排集群的切换由**部署配置**决定。
  若策略携带后端标识，「定义与策略对象中均不出现具体后端标识」这条约束随之被破坏。
- **策略承载与执行环境无关的治理意图**：`SandboxPolicy` 除资源上限外，
  还含**空闲回收时长**（`idleTimeoutSeconds`，0 表示不启用）与**隔离模式**
  （`isolation`：`PROCESS` / `CONTAINER`）。
  两者都是**平台口径**，由各后端翻译成各自环境的手段
  （容器化后端翻译为工作目录挂载与否，编排集群后端翻译为 Pod 是否挂载工作卷）——
  契约侧只表达意图，不出现任何具体执行手段。

### 语义检索扩展契约的边界（本期只提供接入契约）

- **扩展是通用检索的<b>并列</b>路径，不是替代**：
  `SemanticRetrievalExtension` 与 `KnowledgeProvider` 是两条并行的检索路径。
  未声明语义扩展的智能体，检索行为与通用文档检索**完全一致**，且无额外开销。
- **本期只落地接入点，不实现本体语义检索算法**：
  契约只表达「扩展如何被识别、如何被调用」——
  本体建模、概念消歧与推理规则留待后续变更。
  因此本契约**不提供任何算法骨架**。
- **扩展标识只出现在配置里**：与「后端由部署配置决定」同构 ——
  智能体定义的结构部分不含任何扩展标识。
- **契约零技术栈**：`SemanticRetrievalExtension` 的签名里
  **不出现**检索服务 SDK 类型、向量库客户端类型、本体框架类型或 HTTP SDK 类型。
  换语义检索实现只需换一个实现类，契约与调用方都不变。
- **失败类型与通用检索分开**：语义检索失败抛
  `SemanticRetrievalException` —— 与 `KnowledgeProviderException` **同构但独立**。
  共用同一类型会让调用方无法区分「通用检索失败」与「语义检索失败」，
  降级策略就无从选择。
- **能力标识 `rag.ontology` 仍是「登记 ≠ 已实现」**：
  本体语义检索算法本期尚未实现 ——
  声明它会在装配期得到**可定位**的错误（能力未注册），
  既不静默忽略，也不由定义校验直接拒标识。


### 子智能体契约的三条边界

- **平台类型，不是框架类型**：契约层的 `SubAgentDeclaration` 是**平台自己的**记录类型，
  签名里不出现任何 `io.agentscope` 类型。框架的
  `io.agentscope.harness.agent.subagent.SubagentDeclaration` 暴露了大量框架接线细节
  （工作区模式与路径、内联提示词体、温度、topP、变体、持久会话、远程子智能体的
  URL 与请求头……）—— 直接把它放进契约层，契约就退化成框架的镜像，
  框架一改契约就破。翻译由 adapter 完成。
- **权限只能收紧**：`SubAgentDeclaration#tools()` 声明的是子智能体
  **额外可用**的工具集合，它必须是父智能体已知工具的**子集** ——
  平台在装配期强制这条约束，放宽请求被拒绝并给出可定位消息。
  契约**不提供**「不继承父级权限」的选项 —— 语义上「不继承」等价于「放宽」，
  与治理要求直接冲突。
- **登记子智能体是 default 空实现**：`PlatformAgentBuilder#subagents(...)` 提供
  `default` 空实现，让「不关心多智能体」的纯 SPI 替身无需改动即可继续工作；
  真正要支持子智能体的实现（adapter 侧）覆盖它。契约上不提供任何返回 `Object`
  或框架对象的擦除门。

### 子智能体留痕契约的两条边界

- **留痕出口在 SPI，落点在 core**：`SubAgentTraceSink` 是平台契约
  （只含 JDK 类型），框架事件到平台留痕事实的翻译留在 adapter 内
  （`SubAgentCallTraceBridge` + `SubAgentTraceMiddleware`），
  留痕的落点（会话事件流）在 core 内 —— 契约、翻译、落点各归其位，
  框架类型不出 adapter 包。
- **留痕出口是 default 空实现**：`PlatformAgentBuilder#subAgentTraceSink(...)`
  提供 `default` 空实现，与 `subagents(...)` 同理 ——
  不注入就不挂载留痕中间件，运行期零开销。
  **未注入留痕出口不等于「派发不留痕」的治理承诺被满足** ——
  需要留痕的业务方必须显式注入
  （core 侧实现为 `SessionEventSubAgentTraceSink`）。

### 调用契约的四条边界

- **端口在 spi，实现落在 adapter**：调用端口 `AgentInvoker`（含 `InvocationResult`）
  声明在本层。真实实现必须落在 adapter —— 框架类型只允许出 adapter；
  而 adapter **不能依赖 runtime**（依赖链是 `core → adapter` 与 `runtime → core`，
  adapter 反向依赖 runtime 会成环），故端口必须落在两者共同的下游，本层正是那个位置。
  同族的 `AgentHandle`（装配产出的句柄契约）也在本层，两者是同一族契约。
- **签名里带被调用的句柄**：先前签名只有 `(sessionId, input)`，
  表达不了「要调哪个智能体」—— 运行期在调用前装配出的句柄被随即丢弃。
  句柄由 `AgentHandle`（平台类型）承载，调用方据此指定被调用的智能体。
  **框架类型不出签名**，调用方永远拿不到需要自行强转的对象。
- **会话隔离由实现侧保证**：端口只接收 `sessionId`，
  「不同会话的短时记忆互不可见」由实现构造运行上下文时绑定会话状态达成，
  契约层不出现任何状态类型。
- **失败必须可定位**：调用失败时 `InvocationResult` 给出**可区分**的原因
  （参数校验 / 装配 / 执行 / 响应提取），且**不含异常堆栈**。
  「调用成功但产出为空」按**失败**处理 —— 那是最容易伪装成正常的一种坏结果。

### 技能契约的四条边界

- **来源可替换，契约零技术栈**：`SkillRepository` 的签名里
  **不出现** Git 客户端类型、`java.sql.*` 或任何 HTTP SDK 类型。
  换来源（版本控制仓库 ↔ 关系型数据库仓库）只换实现类，
  契约、能力与智能体定义均不变。
- **技能必须有名称与描述**：`SkillDescriptor` 的 `name()` 与 `description()`
  是**必填**字段 —— spec 要求「加载后的技能 SHALL 具备可供模型理解的能力描述」。
  缺一即视为非法技能资源，来源实现 SHALL 加载失败并给出可定位原因，
  SHALL NOT 静默跳过。
- **治理状态是契约的一部分**：候选技能的**待扫描 / 扫描未通过 / 待审批 /
  已批准 / 已拒绝**状态写在 `SkillCandidateStatus` 里，
  因为「待审批的候选 SHALL NOT 进入可用技能集」这条判定必须发生在能力自身，
  面向契约编程的调用方需要读到它才能解释某个候选为何没进可用技能集。
  **只有「已批准」可晋升**。
- **晋升与使用都留下可回溯的痕迹**：`SkillPromotion` 同时承载
  **来源、扫描结论、晋升时间**与**审批人、审批时间**；
  扫描未通过与审批拒绝<b>同样留痕</b> —— spec 明确要求
  「记录中包含扫描未通过的结论」「审批记录包含拒绝结论」。
  `SkillUsage` 承载**调用次数**与**最近使用时间**，
  使「长期未使用」这一判定对调用方可见，而不是某实现类的私有状态。

### MCP 契约的五条边界

- **传输实现可替换，契约零技术栈**：`McpClient` 的签名里
  **不出现** MCP SDK 类型、HTTP 客户端类型或子进程类型。
  换传输方式（HTTP ↔ SSE ↔ STDIO）只换一个实现类，
  契约、能力与智能体定义均不变。
- **原名与调用名是两个名字**：`McpToolDescriptor` 同时携带
  `name()`（服务器提供的原始工具名）与 `qualifiedName()`
  （平台注册与调用时使用的名字，**带命名空间前缀**）。
  混淆两者会导致「前缀生效了但调用仍用原名」这类半生效状态。
- **治理三件套收敛到一个入口**：权限策略、速率限制与调用审计
  都由 `McpToolInvoker.invoke` 一条路径承载 ——
  否则会出现「走了审计但没走限流」的旁路，约束退化成约定而非事实。
- **拒绝与限流必须可区分**：`McpCallStatus` 区分
  `SUCCESS` / `TOOL_FAILED` / `PERMISSION_DENIED` / `RATE_LIMITED` / `ERROR`；
  限流另抛 `McpRateLimitExceededException` ——
  「被策略拒绝」与「被限流拒绝」的处置完全不同，不能共用一个异常类型。
- **限流键是工具名**：`McpRateLimiter` 按**工具调用名**计数 ——
  一个工具被限流时，同一智能体的其他工具不受影响。
- **审计记录可检索**：`McpAuditSink` 提供**按工具名与时间**的检索入口 ——
  若检索只是某个实现类的私有方法，面向契约编程的调用方就拿不到审计内容。

### 编排契约的五条边界

- **意图解析只回答「是什么」，不回答「做什么」**：
  `IntentResolverPort.resolve` 只给出意图标识、置信度与槽位，
  「接下来执行哪个动作」由编排层决定 ——
  把两者混在一起，「加一种意图」就变成「改编排代码」。
- **兜底必须显式**：`IntentResolution.fallback()` 为 `true` 表示「没匹配到任何规则」。
  若兜底与正常识别无法区分，意图识别失败就会伪装成「识别成了某个奇怪意图」，
  调用方会照着错误意图继续往下走。
- **澄清阈值是契约级常量**：`Constants.CLARIFICATION_THRESHOLD` 写在契约里，
  不由各实现自行决定 —— 否则「换实现不改调用方」当场失效，
  同一句话会在不同实现下得到不同的交互行为。
- **派发与结果回收是两步**：`SubAgentExecutorPort.dispatch` **立即**返回
  `SubAgentTaskHandle`，结果由 `awaitResult` 回收。
  若派发是同步的（派发即等结果），
  调用方就**永远拿不到任务标识** ——
  那时「取消」只能作用于一个早已完成的任务，形同虚设。
- **MCP 调用端口是继承而非另起一套**：
  `McpToolInvokerPort` **继承** `spi.mcp.McpToolInvoker`，
  以默认方法叠加工具发现、参数校验与超时调用 ——
  另起一套 MCP 调用契约会同时存在两个入口，
  「哪个才是受控路径」无从回答，权限与限流就可以被绕开。
  既有实现（core 的 `McpToolGateway`）因此**零改动**即可满足本端口。

### 平台策略与技术栈执行分离检索与沙箱的**平台语义**（筛选、注入编排、租约、并发互斥、镜像白名单、
会话隔离、产物投递记录、回收清理）属 **core** 的能力实现；
**技术栈执行**（HTTP 检索服务调用、容器与集群的 CLI 调用）属 **adapter**。
契约（spi）只描述两者之间的行为，不含任何技术栈类型。

MCP 同理：**平台语义**（服务器取舍、连接失败的必需/非必需处置、
工具启用禁用筛选、命名空间前缀、重名拒绝、权限策略映射、
按工具限流、调用审计）属 **core** 的 `McpClientCapability`；
**技术栈执行**（JSON-RPC over HTTP、SSE 帧解析、子进程标准输入输出）属 **adapter**。

## 能力标识全表（15 项，契约不得增删改拼写）

SPI 层不定义能力实现，但能力标识是跨层共享的契约，全表如下
（权威定义在 `agent-platform-spec` 的 `CapabilityConfigSchema`，其 README 有一致性自动化守护）：

<!-- capability-ids:start -->
`memory.shortterm`, `memory.working`, `memory.longterm`, `memory.episodic`, `memory.mindstate`, `rag.generic`, `rag.ontology`, `sandbox`, `skills`, `mcp.client`, `mcp.server`, `tracing`, `multiagent`, `permission`, `toolsearch`
<!-- capability-ids:end -->

> **登记 ≠ 已实现**：全表是**契约**（15 项，标识不得增删改拼写）。
> 其中 `rag.ontology`、`toolsearch`
> **已登记但尚无能力实现** —— 声明了却无实现时，装配期抛
> `CapabilityNotRegisteredException`（消息直指该标识），不静默忽略。
>
> `multiagent` **已实现** —— 声明即装配，三个配置键均真实生效。
>
> `memory.mindstate` **已实现** —— 心智状态与情景记忆分属不同层；
> 声明即装配，不声明则不产生任何存储与读写行为。

各能力的配置项与取值约束见 `agent-platform-spec/README.md` 的对应表格。

## 依赖约束

| 允许 | 禁止 |
|---|---|
| JDK（`java.*`） | `io.agentscope:*`（含传递引入） |
| `agent-platform-spec`（声明契约） | Spring / 数据库 / 向量库 / 容器编排 SDK / 记忆框架客户端 / 检索服务 SDK |

强制手段：父 pom 的 Enforcer 规则在本模块上以 `combine.self="override"` + `excludes=io.agentscope:*` +
`searchTransitive=true` 覆盖 —— **连传递引入的 agentscope 依赖也会被封杀**，违反即构建失败。

`SpiPurityTest` 另外扫描 `target/classes` 的全部 `.class` 常量池，
断言产物中不含 `io/agentscope` 字符串 —— 即使有人绕过 Maven 依赖声明直接引用，
编译产物也会被拦下。

## 测试

```
mvn -f agent-platform/pom.xml -pl agent-platform-spi test
```

`SpiPurityTest` 的行为：`target/classes` 缺失或零 class 时**硬失败**
（不使用 `Assumptions` 跳过），确保"零框架依赖"这条约束始终被真实校验。
