# agent-platform-spec

智能体声明格式（`AgentSpec`）与其严格校验器。

## 模块职责与边界

本模块只负责**声明的数据结构**与**声明的合法性校验**，不负责任何运行时行为。

- **零框架依赖**：不依赖 `io.agentscope:*`，也不依赖 Spring / 数据库 / 向量库等任何技术栈。
  声明格式是业务方与平台之间的契约，必须能被任何工程（包括非 Java 工程）消费，
  因此只能使用 JDK 类型（`String` / `Map` / `List` / `Number` / `Boolean`）。
- **不包含运行时**：没有会话管理、没有工具执行、没有能力装配。运行时装配属于 `agent-platform-core`。
- **与 `agent-platform-spi` 的关系**：`spi` 依赖 `spec`（`CapabilityContext.spec()` 返回 `AgentSpec`），
  两者同为最底层模块，均零框架依赖。

## 对外暴露的类型清单

| 类型 | 职责 |
|---|---|
| `AgentSpec` | 智能体声明根对象，覆盖元数据、模型、提示词、能力、工具、集成、子智能体、会话策略、工作区与上下文压缩策略 |
| `Metadata` | 身份元数据：名称、版本、描述、负责人 |
| `ModelSpec` | 模型配置：供应商标识、模型标识、采样参数、降级模型、最大迭代次数、执行超时 |
| `CapabilitySpec` | 单项能力声明：能力标识 + 该能力的配置项 |
| `ToolSpec` | 单项工具声明：工具标识、权限策略、工具配置 |
| `IntegrationSpec` | 外部集成服务器声明：集成标识、类型、端点、启用标志、差异化配置 |
| `SubAgentSpec` | 子智能体声明：名称、描述、引用的定义版本（名称+版本）、能力覆盖 |
| `SessionPolicy` | 会话策略：会话超时、最大轮次、历史窗口、是否跨会话保留 |
| `WorkspaceSpec` | 工作区声明：工作区模式与路径（**可选段落** —— 未声明表示「未声明」，不是「取了个缺省值」） |
| `CompactionSpec` | 上下文压缩策略：触发压缩的消息条数、压缩后保留的消息条数（**可选段落**） |
| `SpecValidator` | 声明校验器：反序列化 + 语义校验，返回可定位的违规列表 |
| `SpecViolation` | 单条违规：字段路径、说明、行号、列号（行列均可空 —— 非文本来源的校验无位置信息） |
| `SpecValidationException` | 校验失败异常，携带全部违规项 |
| `SpecVersion` | 语义化版本判定（版本号合法性的**唯一来源**，校验器与注册表共用） |
| `SpecRegistry` | 定义版本与身份管理：按名称与版本登记多版本定义，同名同版本重注册覆盖并返回旧定义 |
| `CapabilityConfigSchema` | 能力配置契约：能力标识全表与每项能力允许的配置键及取值约束 |
| `yaml.AgentSpecParser` | YAML 解析器：严格字段校验，未知字段报错并定位到**行列**（公开签名零 YAML 库类型） |
| `yaml.SpecParseException` | YAML 解析失败异常，携带全部违规项（字段路径 + 行号 + 列号） |
| `official.OfficialSpec` | 既有「Markdown + YAML 前置元数据」格式的声明（保留描述、模型、迭代次数、工具、技能、工作区与压缩策略） |
| `official.OfficialSpecReader` | 既有格式读取器：读取 front matter 与正文，格式非法时报可定位的错误 |
| `official.OfficialSpecConverter` | 既有格式 → 平台统一格式的转换器（**语义等价**；缺少必需描述字段时失败且不产出部分结果） |
| `dsl.AgentSpecBuilder` | 代码式定义构造器（产出与 YAML 解析**同构**的定义） |
| `dsl.AgentSpecDsl` | 代码式定义的继承式入口（一个智能体一个类） |

## 能力标识全表（15 项，契约不得增删改拼写）

下表是能力标识的**权威清单**，与实现 `CapabilityConfigSchema.CAPABILITY_IDS` 一一对应。
`SpecValidatorTest` 会从本 README 抽取标识列表并与实现比对，防止文档与实现漂移。

<!-- capability-ids:start -->
`memory.shortterm`, `memory.working`, `memory.longterm`, `memory.episodic`, `memory.mindstate`, `rag.generic`, `rag.ontology`, `sandbox`, `skills`, `mcp.client`, `mcp.server`, `tracing`, `multiagent`, `permission`, `toolsearch`
<!-- capability-ids:end -->

> **登记 ≠ 已实现**：能力标识全表是**契约**（由 plan 的 Global Constraints 锁定），
> 登记的是「哪些能力标识可被声明」。当前仓库中
> `rag.ontology`、`toolsearch`
> **已登记但尚未实现**（语义检索属 tasks.md 7.8；工具检索属后续任务）。
> 声明了却无实现的能力，装配期会抛
> `CapabilityNotRegisteredException`（消息直指该标识）——
> **既不静默忽略，也不由 spec 校验拒标识**。
>
> `multiagent` **已实现**（`MultiAgentCapability`）——
> 声明即装配，三个配置键均真实生效。
>
> `memory.mindstate` **已实现**（`MindStateCapability`）——
> 心智状态与情景记忆分属不同层：情景记忆存「发生过的事」，
> 心智状态存「推断出的判断」。声明即装配；不声明则不产生任何存储与读写行为。

各能力允许的配置项与取值约束：

| 能力标识 | 允许的配置键 | 取值约束 |
|---|---|---|
| `memory.shortterm` | `maxMessages`、`maxTokens` | Integer |
| `memory.working` | `maxTasks`、`maxItemsPerTask`、`eviction` | Integer / Integer / 枚举 `LRU`、`FIFO` |
| `memory.longterm` | `topK`、`halfLifeHours`、`minWeight`、`store` | Integer / Integer / Double / 枚举 `PG_VECTOR`、`IN_MEMORY` |
| `memory.episodic` | `topK`、`halfLifeHours`、`minWeight`、`store`、`consolidationEnabled`、`consolidationIntervalMinutes` | Integer / Integer / Double / 枚举 `MEM0`、`IN_MEMORY` / Boolean / Integer |
| `memory.mindstate` | `store`、`visibleDimensions`、`topK` | 枚举 `memory.mindstate.pgvector`、`memory.mindstate.in-memory`（**存储实现标识** —— 未注册时装配期失败，不静默回退）/ List（**维度可见性** —— 空清单表示「全部维度可见」）/ Integer |
| `rag.generic` | `topK`、`injectLimit`、`knowledgeIds`、`semanticExtension`、`provider` | Integer / Integer / List / String（**语义检索扩展标识** —— 声明即走语义扩展路径；本期**仅接入契约**，不实现本体语义检索算法；未配置则检索行为与通用文档检索完全一致且无额外开销）/ 枚举 `http-retrieval`、`local-lexical`、`default`、`in-memory` |
| `rag.ontology` | `topK`、`knowledgeIds`、`provider` | Integer / List / 枚举 `ONTOLOGY`、`DEFAULT`（**尚未实现** —— 语义检索属 tasks.md 7.8） |
| `sandbox` | `timeoutSeconds`、`idleTimeoutSeconds`、`imageWhitelist`、`isolation`、`cpuLimit`、`memoryLimitMb`、`ephemeralStorageMb`、`leaseWaitPolicy`、`leaseWaitSeconds`、`artifactTargets` | Integer / Integer / List / 枚举 `PROCESS`、`CONTAINER` / Double / Integer / Integer / 枚举 `WAIT`、`REJECT` / Integer / List |
| `skills` | `maxSkills`、`source`、`onSourceFailure`、`enabledSkills`、`disabledSkills`、`requireApproval`、`scanEnabled`、`unusedThresholdDays` | Integer / List（来源标识，取值 `GIT`、`DB`、`FILE`）/ 枚举 `BLOCK`、`CONTINUE` / List / List / Boolean / Boolean / Integer |
| `mcp.client` | `timeoutMillis`、`initializationTimeoutMillis`、`transport`、`servers`、`namespace`、`disabledTools`、`perToolPolicy`、`defaultPolicy`、`rateLimit`、`rateLimitWindowSeconds`、`onServerFailure` | Integer / Integer / 枚举 `STREAMABLE_HTTP`、`SSE`（**仅覆盖「POST 后响应体为事件帧序列」形态**，标准 MCP SSE 的 GET 长连接推送形态未实现）、`STDIO` / List / String / List / Map（工具名 → 策略，**按调用名或原始工具名命中**）/ 枚举 `ALLOW`、`DENY`、`REQUIRE_APPROVAL`（**未显式配置时跟随 `permission.defaultPolicy`**）/ Integer / Integer / 枚举 `BLOCK`、`CONTINUE` |
| `mcp.server` | `timeoutMillis`、`initializationTimeoutMillis`、`transport`、`namespace`、`exposedTools` | Integer（**本期无生效对象**，配了即报错）/ Integer（**本期无生效对象**，配了即报错）/ 枚举 `STREAMABLE_HTTP`、`SSE`、`STDIO`（**本期无生效对象**，配了即报错）/ 枚举 `DEFAULT` / List（**本期仅声明识别与参数定义校验** —— 完整 MCP 服务端推迟至后续变更；配置后装配期报「服务端端点未实现」） |
| `tracing` | `enabled`、`exporter` | Double（当前仅区分 0 与非 0）/ 枚举 `OTLP`、`CONSOLE`、`NONE` |
| `multiagent` | `maxDepth`、`maxAgents`、`strategy` | Integer（**递归拆分深度上限** —— 当前只支持一层子智能体，配 >1 时装配期拒绝）/ Integer（**子智能体数量上限**，超限装配期拒绝）/ 枚举 `SEQUENTIAL`、`PARALLEL`、`HIERARCHICAL`（**编排策略** —— 决定提示词中的派发说明） |
| `permission` | `defaultPolicy`、`perTool`、`knownTools` | 枚举 `ALLOW`、`DENY`、`REQUIRE_APPROVAL` / Map（工具名 → 策略）/ List |
| `toolsearch` | `limit`、`topK` | Integer / Integer（**尚未实现**） |

配置项校验规则：

- **未知配置键** → 拒绝，违规字段路径形如 `capabilities[0].config.<key>`。
- **取值超出枚举范围** → 拒绝，违规信息含字段路径与允许取值。
- **取值类型不符** → 拒绝，违规信息含字段路径、期望类型与实际类型。

### 配置键迁移说明

- **`tracing.sampleRatio` → `tracing.enabled`**（破坏性变更）：
  旧键**已被移除**，写 `sampleRatio` 会被校验器判为未知配置键而拒绝（非静默忽略）。
  改名的原因：框架的追踪中间件只有无参构造器，平台无法把采样率数值传给框架，
  因此平台侧不存在「按比例抽样」的真实能力 —— `sampleRatio=0.5` 与 `sampleRatio=1.0`
  的行为完全相同，旧键名不副实。
  新键 `enabled` 的语义如实为**「当前仅区分 0 与非 0」**：`0` 表示关闭追踪
  （不挂载中间件，真正零开销），任何非 0 值表示开启。
  真正的比例采样需框架侧支持采样率入参后再引入，届时会另立新键。

### 记忆层各配置键的生效语义

配置键**被校验**不等于**被生效**。下表逐键列出实际行为：

| 能力 | 配置键 | 生效语义 |
|---|---|---|
| `memory.shortterm` | `maxMessages` | 会话内保留的消息**条数上限** —— 超出时淘汰最旧的消息（写入侧淘汰，存储里的条数真的有界） |
| `memory.shortterm` | `maxTokens` | 会话内消息的**总量上限**（按 1 token ≈ 4 字符估算）—— 超出时从最旧的一条开始淘汰 |
| `memory.working` | `maxTasks` | 同时存活的**任务数上限** —— 超出时按淘汰策略淘汰一个任务 |
| `memory.working` | `maxItemsPerTask` | 单个任务的**条目数上限** —— 超出时淘汰该任务内最早写入的一条 |
| `memory.working` | `eviction` | 淘汰策略：`FIFO`（淘汰**最早创建**的任务）/ `LRU`（淘汰**最久未访问**的任务）。「使用」的粒度是**任务** —— 任务项没有单独读取入口 |
| `memory.longterm` | `topK` | 长期记忆召回**条数上限** |
| `memory.longterm` | `halfLifeHours` | 长期记忆的**半衰期**（小时）—— 经过它权重减半 |
| `memory.longterm` | `minWeight` | 长期记忆的**权重下限** —— 低于它的记录退出活跃召回集 |
| `memory.longterm` | `store` | 存储实现选择（`PG_VECTOR` / `IN_MEMORY`）—— 装配期按它解析生效存储 |
| `memory.episodic` | `topK` | 情景记忆召回**条数上限** |
| `memory.episodic` | `halfLifeHours` | 情景记忆的**半衰期**（小时） |
| `memory.episodic` | `minWeight` | 情景记忆的**权重下限** —— 低于它的情景退出活跃召回集但保留归档 |
| `memory.episodic` | `store` | 存储实现选择（`MEM0` / `IN_MEMORY`）—— 装配期按它解析生效存储 |
| `memory.episodic` | `consolidationEnabled` | 是否启用**定期归并** —— 默认关闭；不显式开启则装配不产生后台线程 |
| `memory.episodic` | `consolidationIntervalMinutes` | 定期归并的**周期（分钟）** —— 必须为正整数；未配置时回落到实现内置默认值 |

**定期归并（情景记忆）**：`consolidationEnabled` 显式开启后才创建调度器并启动；
默认关闭 —— 装配不该在用户没要求的情况下引入周期性的隐式行为。
`consolidationIntervalMinutes` 决定「多久归并一次」，装配期把它落到调度器上；
取值必须为正整数，否则**装配期失败**并指明配置非法。

**衰减归并在 core（R-T5-3）**：`halfLifeHours` / `minWeight` 落到 core 层的
衰减策略上，作用于存储返回的记录 —— 换存储不会让衰减口径漂移。

**存储选择（与后端选择同构）**：`store` 在**装配期**解析出生效的存储 ——
智能体定义的结构部分不含任何存储标识，换存储时同一份定义无需修改。
- `IN_MEMORY` 表示「用装配期注入的那个存储」，不需要注册；
- 其余取值必须由**部署侧注册**，否则**装配期失败**并指明存储不可用 ——
  **不静默回退**到默认存储（否则用户改了配置却仍写进内存态存储，系统还不吭声）。

### `permission` 的逐工具策略
- `perTool` 形如 `{"rm_rf": "DENY"}` —— 键为工具名，值为该工具的权限策略，
  取值集合与 `defaultPolicy` **完全一致**（`ALLOW` / `DENY` / `REQUIRE_APPROVAL`）。
  显式声明的工具按其自身策略执行，优先级高于默认策略。
- `perTool` 的**值域由 spec 校验器负责**（schema 的类型系统只能表达「这是一个 Map」，
  无法表达「Map 的 value 受某个枚举约束」）；
  `knownTools` 是已声明的工具名清单，用于校验 `perTool` 引用的工具是否已知。

### `rag.generic` 的检索后端与注入上限

- `provider` 列出平台内置的两种检索后端：
  `http-retrieval`（外部检索服务，HTTP 形态）与 `local-lexical`（本地词形检索）。
  后端名只出现在**配置**里 —— 智能体定义的结构部分不含后端标识，
  切换后端时同一份定义无需修改。
  **枚举取值与真实后端 id 逐字一致**（标识的唯一来源是 `KnowledgeProviderIds`），
  否则配置写对了也必然匹配不上后端。
  后端在当前环境不可用时**装配期失败**并指明后端不可用，**不静默回退**。
- `topK` 与 `injectLimit` 是**两件事**：
  `topK` 决定「检索多少条」，`injectLimit` 决定「注入提示词多少条」。
  注入条数取两者与实际命中数的最小值。
- 知识库不可用或检索失败时，平台记录失败并**降级为无检索结果继续运行**，
  不使整个运行失败。

### `sandbox` 的资源限制、租约与后端中立性

- `cpuLimit` / `memoryLimitMb` / `ephemeralStorageMb` / `timeoutSeconds` 是四类资源上限，
  它们在创建沙箱时**真实落到执行环境**（容器参数 / Pod 资源限额与
  `activeDeadlineSeconds`），不是只记在配置里。
- `imageWhitelist` 是**精确匹配**的白名单：
  白名单外的镜像创建被拒绝并给出可定位错误，**不创建任何实例**。
  不做前缀匹配或通配 —— 否则白名单会退化成「名字含某段字符串即放行」。
- `leaseWaitPolicy` 决定租约冲突时的行为：
  `WAIT`（等待至多 `leaseWaitSeconds`）或 `REJECT`（立即返回占用状态）。
  两者都保证**同一沙箱在任一时刻至多被一个执行占用**。
- `artifactTargets` 是**声明的产物投递目标清单** —— 投递记录含**来源会话**与
  **来源沙箱**。清单**约束行为**：向未声明的目标投递**被拒绝**并给出可定位错误；
  未配置 `artifactTargets`（清单为空）时**任何投递都被拒绝** ——
  「没声明就不许投」比「没声明就全都能投」更安全，
  与镜像白名单「不在白名单内即拒绝」的语义一致。
- `idleTimeoutSeconds` 是**空闲回收时长**（秒，0 表示不启用）。
  启用后，调用方经能力的空闲回收入口触发：
  超过该时长未被使用的沙箱实例被回收（后端资源释放，未投递的临时文件随之清理），
  正被占用的实例不回收。平台**不自带后台线程** ——
  回收时机由调用方决定，「能力未声明即无行为」这条保证才得以保持。
- `isolation` 是**隔离模式**（`PROCESS` / `CONTAINER`）——
  平台治理意图，由各后端翻译成各自环境的手段
  （容器化后端翻译为工作目录挂载与否，编排集群后端翻译为 Pod 是否挂载工作卷）。
- **`sandbox` 的配置键中不含任何后端标识** —— 容器化与编排集群的切换由**部署配置**决定，
  智能体定义与策略对象中均不出现具体后端标识。

### `skills` 的多来源加载、筛选与治理

技能能力（`skills`）在**装配期**完成三段流水线：
**多来源加载 → 启用禁用筛选 → 提示词注入**。运行期不再逐次判断。

- `source` 是**启用的来源清单**（不是单值）。平台内置**三种**来源：
  - `GIT`（**版本控制仓库**）—— spec 点名的来源之一；
  - `DB`（**关系型数据库仓库**）—— spec 点名的来源之一；
  - `FILE`（**内置文件目录技能来源**）—— 平台**额外内置**的第三种来源，
    不依赖任何外部系统，使「多来源聚合」在无外部环境时也能被真实验证。

  > **与 spec 措辞的关系（如实标注）**：spec 正文写「平台 SHALL 支持从**至少三种**来源
  > 加载技能：版本控制仓库、关系型数据库仓库」—— 说「三种」却只点名两类，
  > 措辞本身不自洽。**spec 点名的两类由 `GIT` 与 `DB` 承载**；
  > `FILE` 是平台为满足「三种来源」与验收场景 5.13 而额外提供的第三种来源，
  > **不属于** spec 点名的两类。该措辞矛盾已记入遗留，请后续修订 spec。

  多个来源可同时启用，加载到的技能**聚合**为一份可用技能集。
  来源标识只出现在**配置**里 —— 智能体定义的结构部分不含来源标识，
  切换来源时同一份定义无需修改。
- `onSourceFailure` 是**单来源加载失败时的处置策略**：
  `BLOCK`（阻断装配）/ `CONTINUE`（以其余来源继续）。
  **失败必定被记录**（含来源标识与原因），SHALL NOT 静默忽略；
  两种策略下失败记录都可见。
  失败同时经审计出口留痕（动作 `skills.load.failed`）。
- `enabledSkills` 与 `disabledSkills` 是**启用清单**与**禁用清单**：
  - 未在启用清单中的技能 **不进入**可用技能集；
  - **禁用清单优先于启用清单** —— 被禁用的技能一律不进入；
  - 同一技能**同时**出现在两个清单 → **装配期报告冲突**
    （装配**照常完成**，冲突技能按「**禁用优先**」排除；
    冲突清单经能力入口 `conflicts()` 对外可见，并经审计出口留痕 ——
    动作 `skills.filter.conflict`）；
  - **「键存在」与「键不存在」可区分**：显式配置**空** `enabledSkills`
    意味着「**一个技能都不要**」（可用技能集为空）；
    **未配置** `enabledSkills` 意味着「不限制」（加载到的技能除被禁用者外全部进入）。
    空清单**不等于**「不限制」。
  - 筛选在**装配期**一次性完成，可用技能集**恰为**筛选结果。
- `requireApproval` 决定晋升是否需**人工审批**：
  待审批的候选技能 **不进入**可用技能集；审批通过后才生效，
  审批记录含**审批人与审批时间**。
- `scanEnabled` 决定是否启用**安全扫描**：
  扫描未通过的候选 **不晋升**，记录中含扫描未通过的结论；
  晋升记录含**来源、扫描结论与时间**。
  - `scanEnabled=true`（**缺省**）→ 执行安全扫描。平台内置一个**保守**扫描器
    （命中破坏性文件操作、远程脚本执行、凭据外泄、提权、关闭防护等危险模式即拒绝，
    **默认偏拒绝**）；部署侧注入自定义扫描器时以注入者为准。
    因此「某候选技能的安全扫描通过 → 该技能被晋升为可用技能」在生产中**可达**。
  - `scanEnabled=false` → **显式跳过扫描**。晋升入口给出
    「安全扫描已被配置显式关闭」的可定位错误，
    该信息与「未提供可用的安全扫描实现」**可区分**；
    两种情况都 SHALL NOT 静默放行。
- `maxSkills` 是**可用技能集条数上限** —— **截断发生在启用/禁用筛选之后**。
  超出上限而被截断的技能**会被记录**（经能力入口 `droppedSkills()` 对外可见，
  并经审计出口留痕 —— 动作 `skills.truncated`），
  **不静默丢弃** —— 用户能识别「启用清单里的某个技能因上限而未进入可用技能集」。
- `unusedThresholdDays` 是**长期未使用的判定阈值**（天）：
  距今超过该时长未被调用的技能可被**识别**为长期未使用并**下线**；
  **从未被调用**过的技能同样算长期未使用。
  平台记录每个技能的**调用次数**与**最近使用时间**。

### `mcp.client` 的服务器声明、工具筛选与治理

MCP 客户端能力在**装配期**完成四段流水线：
**声明解析 → 连接建立 → 工具筛选与前缀化 → 治理接线**。

- **服务器声明**来自智能体定义的**集成声明段落**（`type` 为 `mcp`）：
  集成标识即服务器名称，`endpoint` 是服务器地址
  （`STDIO` 传输下是**启动命令**），`config` 里可写
  `transport` / `namespace` / `required` / `env` / `headers`。
  `servers` 配置决定**启用哪些集成**：缺省表示启用全部 `mcp` 集成，
  配置后只启用清单内的集成。
- `required` 决定连接失败的处置：
  - **必需服务器**（`required=true`，缺省）连接失败 → **装配期失败**，
    错误消息**指明是哪个服务器**，SHALL NOT 静默降级；
  - **非必需服务器**（`required=false`）连接失败 → **记录失败**
    （审计动作 `mcp.connect.failed`）并按 `onServerFailure` 继续：
    `CONTINUE`（缺省，以其余服务器继续）/ `BLOCK`（阻断装配）。
  - `onServerFailure` 缺省为 `CONTINUE` —— 服务器声明里的 `required`
    已经表达了逐台意图（`required=false` 即「连不上可以继续」），
    缺省若是 `BLOCK`，`required=false` 就会名存实亡。
- `namespace` 是**命名空间前缀**：该服务器的工具以 `前缀_原名` 注册，
  **调用时使用带前缀的名称** —— 注册名与调用名必然一致。
  缺省（空串）表示不加前缀。
- `disabledTools` 是**被禁用的 MCP 工具清单**：
  被禁用的工具**不被注册**，同服务器的其余工具正常注册。
  清单按**调用名**或**原始工具名**命中 —— 用户看定义时通常只知道原始名，
  只认调用名会让禁用清单形同虚设。
- **重名即拒绝注册**：同一智能体注册的全部工具名 SHALL 唯一。
  MCP 工具之间、或 MCP 工具与智能体自身声明的工具之间重名，
  装配期即**拒绝注册并指明冲突的工具名**（已注册的工具不受影响）。
- `perToolPolicy` 与 `defaultPolicy` 是 MCP 工具的**权限策略**，
  取值词汇与 `permission` 能力**完全一致**（`ALLOW` / `DENY` / `REQUIRE_APPROVAL`）——
  不另造第二套词汇。
  **拒绝策略的工具 SHALL NOT 被执行**；
  **询问策略**的调用在获得审批前同样不执行。
  - `perToolPolicy` 的工具名按**调用名**或**原始工具名**命中 ——
    与 `disabledTools` **同一口径**。用户看定义时通常只知道原始名，
    只认调用名会让策略不命中 → 回落默认策略 → **本该拒绝的工具被真实执行**。
  - **执行链路与 `permission` 能力相互独立**：MCP 工具的权限判定在
    **平台网关内**完成（`McpToolGateway`），**不经**框架权限引擎；
    `mcp.client` 的逐工具策略只对 MCP 工具生效。
  - **缺省语义跟随 `permission`**：`mcp.client.defaultPolicy` **未显式配置**时，
    跟随 `permission.defaultPolicy`（声明了 `permission` 能力时其缺省为 `DENY`）；
    显式配置 `mcp.client.defaultPolicy` 则优先。
    只有**未声明** `permission` 能力时，MCP 工具才缺省 `ALLOW`。
    两者缺省若相反（MCP 放行、其余拒绝），用户无从察觉 ——
    「配一处即可管控全部工具」是权限体系最基本的直觉。
  - MCP 工具名会**回填进框架权限上下文的已知工具清单** ——
    默认拒绝时它们同样获得显式 deny 规则（审计原因记为「平台策略拒绝」
    而非「用户不可用」）。
- `rateLimit` 与 `rateLimitWindowSeconds` 是**按工具维度**的速率限制：
  窗口内调用次数超过上限的调用被**拒绝**并返回**可区分的限流错误**
  （`McpRateLimitExceededException`，与权限拒绝在类型与审计状态上均可区分），
  **同一智能体的其他工具调用不受影响**（限流键是工具名）。
- `timeoutMillis` 与 `initializationTimeoutMillis` 分别落到
  **单次工具调用**与**连接初始化握手**的真实超时上。
  - STDIO 传输下，子进程的 `stdout` 读取是阻塞的 ——
    服务器不回应时**强制终止子进程**并抛出带**服务器名与超时值**的
    `McpClientException`，**装配线程不会被永久挂住**。
- **SSE 形态的限制**：当前仅覆盖「POST 后响应体为事件帧序列」形态；
  标准 MCP SSE 的「先 GET 建立长连接、再经该连接推送」形态**未实现**。
- **每次调用都被审计**：记录**调用主体、工具名、参数摘要、结果状态与时间**，
  可按**工具名与时间**检索。参数摘要承载「调了什么」而不落完整入参。
  被拒绝、被限流与调用失败的调用**同样留痕**。

### `mcp.server` 的本期范围（声明识别与参数定义校验）

- `mcp.server` 是**平台作为 MCP 服务端的扩展接入点**。
  tasks.md 6.8 明确「本期仅保留声明识别与工具参数定义校验能力」——
  因此本期实现两件事：
  1. **声明识别**：识别该扩展能力已被声明（`declared()` 返回真）；
  2. **工具参数定义校验**：`exposedTools` 中每个工具的 `parameters`
     必须是合法的对象 schema（`type` 合法、`object` 时必须声明 `properties`），
     非法即**拒绝注册并给出可定位的错误**（消息含工具名与具体问题）。
- **未声明时不提供服务端端点且无额外开销** ——
  能力未装配时全部入口抛 `IllegalStateException`，不产生任何行为。
- **推迟至后续变更（P3）**：**完整的 MCP 服务端**（协议握手、工具托管与对外发布）
  本期**不实现**。框架侧亦无 MCP 服务端实现 ——
  AgentScope Java 2.0.4 只提供 MCP 客户端（见 adapter 的 `COMPATIBILITY.md` §3）。
- **「服务端端点未实现」必须可见**：声明该能力并配置 `exposedTools` 时，
  装配期会得到**「服务端端点尚未实现」的可定位错误**
  （`McpServerNotImplementedException`，消息指明 P3 推迟至后续变更）。
  「装配成功却什么都没发生」比明确报错更糟 ——
  用户会以为工具已经可被外部 MCP 客户端调用。
  **不配置** `exposedTools` 的**纯声明识别**场景仍然可用。
- **尚未生效的键被显式拒绝**：`timeoutMillis`、`initializationTimeoutMillis`
  与 `transport` 在契约中已登记，但服务端端点属 P3 推迟 ——
  当前**没有可生效的对象**，装配期配了就**明确报错**，
  绝不接受「配了却没反应」（校验通过 ≠ 生效）。

## 完整示例文档

`src/main/resources/examples/customer-service-agent.yaml` 是一份**可执行**的完整示例 ——
覆盖能力开关、工具策略、MCP 声明、子智能体、会话策略、工作区模式与上下文压缩策略。

它不是「文档里的片段」，而是**被测试跑过的定义**：

- `AgentSpecExampleDocumentTest` 用真实的解析器与校验器跑它 ——
  示例一旦与实现漂移，测试立即失败；
- 该测试还逐字比对示例里的**每一个能力配置键**与 `CapabilityConfigSchema` ——
  不存在「文档里有、代码里没有」的键。

照抄该文件即可得到一份合法的智能体定义。

## 依赖约束

| 允许 | 禁止 |
|---|---|
| JDK（`java.*`） | `io.agentscope:*`（含传递引入） |
| Jackson（仅用于声明格式的 JSON 解析） | Spring / 数据库 / 向量库 / 容器编排 SDK |
| SnakeYAML（仅用于声明格式的 YAML 解析，**实现层**） | 序列化库类型出现在**公开契约签名**里 |

强制手段：父 pom 的 Enforcer 规则在本模块上以 `combine.self="override"` + `excludes=io.agentscope:*` +
`searchTransitive=true` 覆盖 —— **连传递引入的 agentscope 依赖也会被封杀**，违反即构建失败。

### 序列化库只出现在实现层

「契约层与序列化库无关」这条约束约束的是**公开签名**，
而不是「项目里不许有序列化库」：

- SnakeYAML 与 Jackson 都是**实现细节** ——
  它们的类**一个都不出现在** `AgentSpecParser` / `OfficialSpecReader` 的
  公开方法签名与返回类型里。
- 解析结果一律是**平台类型**（`AgentSpec` / `SpecViolation` / `OfficialSpec`），
  调用方拿到的是平台模型，不认识任何库的类。
- 换 YAML 实现只改本模块内部代码，**契约与调用方都不变**。
- 守护：`AgentSpecParserTest#parserApiMustNotExposeYamlLibraryTypes`
  逐个检查公开方法的参数与返回类型，出现库类型即失败。

## 声明格式的三条入口

本模块提供三条产出 `AgentSpec` 的入口，**产出同一种类型**：

| 入口 | 用途 | 失败表现 |
|---|---|---|
| `yaml.AgentSpecParser` | 平台统一格式的 YAML 定义 | 抛 `SpecParseException`，携带**字段路径 + 行号 + 列号** |
| `official.OfficialSpecReader` + `official.OfficialSpecConverter` | 既有「Markdown + YAML 前置元数据」格式 | 抛 `OfficialSpecException`；转换失败**不产出部分结果** |
| `dsl.AgentSpecBuilder` / `dsl.AgentSpecDsl` | 代码式定义 | 构造器不校验；校验由 `SpecValidator` 承担 |

**同构是混合装配的前提**：三条入口产出同一种 `AgentSpec`，
声明式与代码式才能合并成**一份**定义、走**同一条**装配路径
（见 core 模块的 `SpecMerger` 与 `AgentAssembler`）。

### YAML 严格校验的两层分工

- **形状层**（`yaml.SpecStructure` + `StrictNodeChecker`）：
  字段是否已知、必填字段是否存在、取值类型是否匹配。
  未知字段在此被拒绝，并给出**字段名 + 行号 + 列号**。
- **语义层**（`SpecValidator`）：枚举取值、数值范围、能力标识可识别性、
  逐工具策略值域等。

两层**各司其职、不重复实现**同一套规则 ——
语义层直接复用 `SpecValidator`，因此 YAML 与 JSON 两条入口的规则**完全一致**，
不存在「YAML 放行、JSON 拒绝」的规则漂移。

### 既有格式转换的语义等价

转换 SHALL 保留既有声明中的模型、**提示词**、工具清单、技能清单、
工作区模式、迭代次数与上下文压缩策略 —— 逐项落位，不丢弃任何一项。

- 技能清单 → `skills` 能力的 `enabledSkills` 配置；
- 工具清单 → 工具声明（缺省权限策略 `ALLOW` —— 转换不凭空造出「拒绝」语义）；
- 工作区模式 → `workspace` 段落；
- 迭代次数 → `model.maxIterations`；
- 上下文压缩策略 → `compaction` 段落；
- 正文 → 内联系统提示词（**无条件保留** ——
  工作区模式与提示词各归其位，互不吞并）。

缺少必需描述字段时**转换失败**且**不产出部分结果**：
转换入口的返回类型是 `AgentSpec`，失败时抛异常，调用方拿不到任何对象。

## 测试

```
mvn -f agent-platform/pom.xml -pl agent-platform-spec test
```

覆盖内容包括：未知 JSON 字段与行列定位、必填项缺失、语义化版本、权限策略枚举、
能力标识识别、契约全表一致性、能力配置键与取值校验、集成与子智能体声明校验、
会话策略校验、工作区与压缩策略校验、
**YAML 未知字段的行列定位**、**既有格式转换的语义等价与失败不留残留**、
**代码式定义与 YAML 解析结果的结构同构**，
以及**本 README 的能力标识清单与实现的一致性比对**。
