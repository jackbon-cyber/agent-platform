# AgentScope 版本兼容矩阵

本文件记录本项目与 **AgentScope Java 2.0.4** 的版本兼容关系、框架已知限制，
以及本项目对框架的依赖边界。

**本文档中带标记的代码块是机器可读的** —— `CompatibilityDocumentTest` 会抽取它们并与
框架运行时实际状态比对。改动版本号或弃用类型清单时，测试会立刻失败。

---

## 1. 版本矩阵

### 1.1 框架构件

| 构件 | 版本 | 在本项目中的角色 | 引入模块 |
|---|---|---|---|
| `io.agentscope:agentscope-core` | 2.0.4 | 消息 / 状态 / 工具容器等框架基础类型 | `agent-platform-adapter` |
| `io.agentscope:agentscope-harness` | 2.0.4 | 框架侧智能体实现（`HarnessAgent`） | `agent-platform-adapter` |
| `io.agentscope:agentscope-dependencies-bom` | 2.0.4 | 托管第三方传递依赖版本（jackson / reactor / opentelemetry / pgvector 等） | `agent-platform/pom.xml`（父 POM） |

> **版本锁定方式**：`io.agentscope:*` 自身构件**不由** `agentscope-dependencies-bom` 托管
> （该 BOM 只托管第三方依赖），因此 adapter POM 中显式声明 `${agentscope.version}`，
> 父 POM 的 `agentscope.version` 属性为 `2.0.4`。

### 1.2 框架构件的 manifest 元信息

实测读取 `agentscope-core-2.0.4.jar` / `agentscope-harness-2.0.4.jar` 的 `META-INF/MANIFEST.MF`：

```text
agentscope-core-2.0.4.jar:
  Implementation-Title: AgentScope Java - Core
  Implementation-Version: 2.0.4
  Implementation-Vendor: Alibaba
  Build-Jdk-Spec: 21

agentscope-harness-2.0.4.jar:
  Implementation-Title: AgentScope Java - Harness
  Implementation-Version: 2.0.4
  Implementation-Vendor: Alibaba
  Build-Jdk-Spec: 21
```

`Implementation-Version` 是 `AgentScopeVersions` 运行时版本探测的**唯一权威来源**
（`Package#getImplementationVersion()` 在常规 classloader 下通常返回 `null`，
故实现改为直接读取 jar manifest）。

### 1.3 本项目侧版本锚点

| 组件 | 版本 | 声明位置 |
|---|---|---|
| JDK | 21 | 父 POM `java.version` |
| AgentScope Java | 2.0.4 | 父 POM `agentscope.version` |
| Spring Boot | 3.3.5 | 父 POM `spring-boot.version` |
| Jackson | 2.17.2 | 父 POM `jackson.version` |
| JUnit Jupiter | 5.10.5 | 父 POM `junit.version` |
| AssertJ | 3.26.3 | 父 POM `assertj.version` |
| OpenTelemetry | 1.61.0 | 父 POM `opentelemetry.version` |
| pgvector | 0.1.6 | 父 POM（版本由 `agentscope-dependencies-bom` 托管） |

> **注意 JUnit 的版本覆盖**：`agentscope-dependencies-bom` 内部管理的是
> `junit-jupiter.version = 6.0.2`，而本项目在父 POM 中**显式覆盖**为 `5.10.5`
> （JUnit 6 要求 Java 17+，且 5.10.5 是本项目当前验证过的版本）。
> 若日后移除该覆盖，BOM 的 6.0.2 会生效 —— 需重新验证全部测试。

### 1.4 机器可读版本声明

以下区块由 `CompatibilityDocumentTest` 抽取并与运行时实际值比对：

```versions
agentscope-core=2.0.4
agentscope-harness=2.0.4
agentscope-dependencies-bom=2.0.4
java=21
spring-boot=3.3.5
jackson=2.17.2
junit-jupiter=5.10.5
assertj=3.26.3
opentelemetry=1.61.0
pgvector=0.1.6
```

---

## 2. 已知限制

### 2.1 弃用 API 全景

AgentScope Java 2.0.4 中带 `@Deprecated(forRemoval = true)` 的公开类型共 **45 个**
（顶层类型，不含嵌套类）。这些类型**将在后续版本移除**，本项目一律不得使用。

按能力域归类如下：

| 能力域 | 弃用类型数 | 本项目应对 |
|---|---|---|
| 记忆层 `io.agentscope.core.memory.*` | 8 | 短期记忆走 `AgentState.getContext()`；长期/情景记忆由平台自建 |
| RAG `io.agentscope.core.rag.*` | 7 | 检索在应用层自建，不使用框架 rag 包 |
| 链路追踪 `io.agentscope.core.tracing.*` | 3 | 改用 OpenTelemetry 中间件 |
| Hook 体系 `io.agentscope.core.hook.*` | 19 | 改用 `io.agentscope.core.middleware.*` |
| 用户输入 `io.agentscope.core.agent.user.*` | 4 | 由 server 层自行接收用户输入 |
| 其他 `io.agentscope.core.agent.*` + `shutdown.*` | 3 | 直接使用 `HarnessAgent`；关停由平台管理 |
| **合计** | **45** | —— |

> **计数口径**：按弃用类型**实际所属的包**归类，同一个类型只计一次。
> `hook` 域的 19 个 = `hook` 包下 18 个（`Hook` / `HookEvent` / `HookEventType` /
> `LegacyHookDispatcher` / 13 个事件类型 / `hook.recorder.JsonlTraceExporter`）。
> 45 = 8 + 7 + 3 + 19 + 4 + 3。

### 2.2 逐项说明

#### 记忆层（8 个）

框架原文（`Memory`）：

> `@deprecated since 2.0.0. Conversation context is now held on
> {@link io.agentscope.core.state.AgentState#getContext()}. This interface is retained as a
> write-only mirror for source compatibility with 1.0.x user code.`

| 弃用类型 | 替代路径 | 本项目应对 |
|---|---|---|
| `io.agentscope.core.memory.Memory` | `AgentState.getContext()` | **不使用**。短期记忆由框架的 `AgentState` 承载，adapter 通过 `AgentStateAccessor` 以**框架无关**的方法（`conversationContext()` / `appendToContext()` / `summary()`）暴露 |
| `io.agentscope.core.memory.LongTermMemory` | 应用层跨会话持久化 | **不使用**。长期记忆由 `agent-platform-core` 的 `LongTermStore` 契约 + PgVector 默认实现承担 |
| `io.agentscope.core.memory.InMemoryMemory` | 应用层实现 | **不使用** |
| `io.agentscope.core.memory.StateBackedMemory` | `AgentState` | **不使用** |
| `io.agentscope.core.memory.AgentStateMemoryView` | `AgentState` | **不使用** |
| `io.agentscope.core.memory.LongTermMemoryMode` | 应用层策略 | **不使用** |
| `io.agentscope.core.memory.LongTermMemoryTools` | 应用层工具 | **不使用**。能力 `memory.longterm` 由平台工具实现 |
| `io.agentscope.core.memory.StaticLongTermMemoryHook` | `MiddlewareBase` | **不使用** |

> **这是本项目最关键的一处绕过**：框架的整个 `memory` 包已标记移除。
> 短期记忆 → `AgentState.getContext()`；长期/情景记忆 → 平台自建（PgVector / mem0 适配器）。

#### RAG（7 个）

框架原文（`GenericRAGHook` / `Knowledge`）：

> `@deprecated since 2.0.0. The rag package is removed; integrate retrieval at the application
> layer.`

| 弃用类型 | 替代路径 | 本项目应对 |
|---|---|---|
| `io.agentscope.core.rag.GenericRAGHook` | 应用层检索集成 | **不使用**。能力 `rag.generic` 由平台实现（`rag.ontology` 已登记在契约全表，实现属 tasks.md 7.8） |
| `io.agentscope.core.rag.Knowledge` | 应用层知识库 | **不使用** |
| `io.agentscope.core.rag.KnowledgeRetrievalTools` | 应用层工具 | **不使用** |
| `io.agentscope.core.rag.RAGMode` | 应用层策略 | **不使用** |
| `io.agentscope.core.rag.model.Document` | 应用层文档模型 | **不使用** |
| `io.agentscope.core.rag.model.DocumentMetadata` | 应用层元数据模型 | **不使用** |
| `io.agentscope.core.rag.model.RetrieveConfig` | 应用层检索配置 | **不使用** |

#### 链路追踪（3 个）

框架原文（`Tracer`）：

> `@deprecated since 2.0.0. Use {@link OtelTracingMiddleware} instead.`

| 弃用类型 | 替代路径 | 本项目应对 |
|---|---|---|
| `io.agentscope.core.tracing.Tracer` | `OtelTracingMiddleware` | **不使用**。能力 `tracing` 走 OpenTelemetry 1.61.0 |
| `io.agentscope.core.tracing.TracerRegistry` | `OtelTracingMiddleware` | **不使用** |
| `io.agentscope.core.tracing.NoopTracer` | `OtelTracingMiddleware` | **不使用** |

> `io.agentscope.core.hook.recorder.JsonlTraceExporter` 同样被弃用，但它位于 `hook.recorder` 包，
> 归入下方「Hook 体系」域计数（19 个），此处不重复计数。

#### Hook 体系（19 个）

框架原文（`Hook`）：

> `@deprecated since 2.0.0. Use {@link io.agentscope.core.middleware.MiddlewareBase} instead.
> Middleware exposes {@code onAgent}, {@code onReasoning}, {@code onActing},
> {@code onModelCall}, and {@code onSystemPrompt} hook points and replaces this entire
> hook system.`

| 弃用类型 | 弃用类型 | 弃用类型 |
|---|---|---|
| `io.agentscope.core.hook.Hook` | `io.agentscope.core.hook.HookEvent` | `io.agentscope.core.hook.HookEventType` |
| `io.agentscope.core.hook.LegacyHookDispatcher` | `io.agentscope.core.hook.PreReasoningEvent` | `io.agentscope.core.hook.PostReasoningEvent` |
| `io.agentscope.core.hook.PreActingEvent` | `io.agentscope.core.hook.PostActingEvent` | `io.agentscope.core.hook.PreCallEvent` |
| `io.agentscope.core.hook.PostCallEvent` | `io.agentscope.core.hook.PreSummaryEvent` | `io.agentscope.core.hook.PostSummaryEvent` |
| `io.agentscope.core.hook.SummaryEvent` | `io.agentscope.core.hook.SummaryChunkEvent` | `io.agentscope.core.hook.ReasoningEvent` |
| `io.agentscope.core.hook.ReasoningChunkEvent` | `io.agentscope.core.hook.ActingEvent` | `io.agentscope.core.hook.ActingChunkEvent` |
| `io.agentscope.core.hook.ErrorEvent` | `io.agentscope.core.hook.recorder.JsonlTraceExporter` | |

> **替代物**：`io.agentscope.core.middleware.MiddlewareBase`（配套 `MiddlewareChain`、
> `TaskReminderMiddleware`、`FinalAnswerFilterMiddleware` 等）。
> 框架的旧 hook 体系被**整体**替换 —— 中间件暴露
> `onAgent` / `onReasoning` / `onActing` / `onModelCall` / `onSystemPrompt` 五个挂点。

#### 用户输入（4 个）

| 弃用类型 | 替代路径 | 本项目应对 |
|---|---|---|
| `io.agentscope.core.agent.user.UserAgent` | 应用层接收用户输入 | **不使用**。用户输入由 server 层接收，经平台侧契约转成框架消息 |
| `io.agentscope.core.agent.user.UserInputBase` | 应用层输入抽象 | **不使用** |
| `io.agentscope.core.agent.user.UserInputData` | 应用层输入数据 | **不使用** |
| `io.agentscope.core.agent.user.StreamUserInput` | 应用层流式输入 | **不使用** |

#### 其他（3 个）

| 弃用类型 | 替代路径 | 本项目应对 |
|---|---|---|
| `io.agentscope.core.agent.StreamingHook` | `MiddlewareBase` + `ReActAgent#streamEvents(List)` | **不使用** |
| `io.agentscope.core.agent.StreamableAgent` | `MiddlewareBase` + `ReActAgent#streamEvents(List)` | **不使用** |
| `io.agentscope.core.shutdown.ShutdownSessionBinding` | 应用层生命周期管理 | **不使用**。会话关闭由平台侧管理 |

### 2.3 类型级无弃用、但**成员级**带弃用标注的类型（区分对待）

本节列出的是**类本身没有 `@Deprecated` 注解**（`getAnnotation(Deprecated.class) == null`），
但其**成员**（字段 / 方法）带弃用标注的类型。

> **与 §2.4 清单的关系**：§2.4 只收录**类型级**带
> `@Deprecated(forRemoval = true)` 的顶层类型。
> 成员级的弃用标注**不会**让整个类型进入 §2.4 清单 ——
> 本项目扫描时按类型级注解判定，嵌套类亦不计入。

| 类型 | 成员级弃用情况 | 说明 |
|---|---|---|
| `io.agentscope.core.ReActAgent` | **字段** `CONFIRM_SINK_KEY`：`forRemoval = false`<br>**方法** `interrupt()`（3 个重载）、`getPermissionEngine()`、`getPermissionContext()`、`getAgentState()`：`forRemoval = false`<br>**方法** `stream(...)`（3 个重载）：**`forRemoval = true`，`since = "2.0.0"`** | **类本身没有 `@Deprecated` 注解**（`getAnnotation(Deprecated.class) == null`），故不属于 §2.4 的 45 个类型级待移除类型。但其 **`stream(...)` 方法带 `forRemoval = true`** —— 这是**方法级移除风险**，不是类型级关注点。`CONFIRM_SINK_KEY` 的弃用原因：权限 HITL 不再用 Reactor Sink，确认结果改由第二次 `agent.call(msgs)` 携带 `ConfirmResult` 投递（见 `applyConfirmResults`） |
| `io.agentscope.core.skill.SkillHook` | 类型级 `@Deprecated`，`forRemoval = false` | 旧技能 hook，已由中间件体系取代，但未标记移除 |
| `io.agentscope.core.tool.ContextStore` / `DefaultContextStore` | 类型级 `@Deprecated`，`forRemoval = false` | 旧上下文存储，未标记移除 |
| `io.agentscope.core.tool.ToolExecutionContext` / `ToolExecutionContextProvider` | 类型级 `@Deprecated`，`forRemoval = false` | 旧工具执行上下文，未标记移除 |
| `io.agentscope.core.agent.AgentBase` / `Event` / `EventType` / `EventSource` | 类型级 `@Deprecated`，`forRemoval = false` | 旧事件模型，未标记移除 |

> **本项目对上述类型一律不使用**，故无论其 `forRemoval` 取值如何，都不在使用面。
>
> **特别注意 `ReActAgent#stream(...)`**：虽然类型本身不在 §2.4 清单中，
> 但该方法的 `forRemoval = true` 意味着**方法级**的移除风险 ——
> 若将来直接使用 `ReActAgent`，应改用 `streamEvents(List)`。

### 2.4 机器可读的弃用类型清单

以下区块列出全部 **45** 个 `forRemoval = true` 的顶层类型，一行一个。
`CompatibilityDocumentTest` 会把它与框架 jar 的**实际**弃用清单逐项比对 ——
文档多写或少写一个类型都会让测试失败。

```deprecated
io.agentscope.core.agent.StreamableAgent
io.agentscope.core.agent.StreamingHook
io.agentscope.core.agent.user.StreamUserInput
io.agentscope.core.agent.user.UserAgent
io.agentscope.core.agent.user.UserInputBase
io.agentscope.core.agent.user.UserInputData
io.agentscope.core.hook.ActingChunkEvent
io.agentscope.core.hook.ActingEvent
io.agentscope.core.hook.ErrorEvent
io.agentscope.core.hook.Hook
io.agentscope.core.hook.HookEvent
io.agentscope.core.hook.HookEventType
io.agentscope.core.hook.LegacyHookDispatcher
io.agentscope.core.hook.PostActingEvent
io.agentscope.core.hook.PostCallEvent
io.agentscope.core.hook.PostReasoningEvent
io.agentscope.core.hook.PostSummaryEvent
io.agentscope.core.hook.PreActingEvent
io.agentscope.core.hook.PreCallEvent
io.agentscope.core.hook.PreReasoningEvent
io.agentscope.core.hook.PreSummaryEvent
io.agentscope.core.hook.ReasoningChunkEvent
io.agentscope.core.hook.ReasoningEvent
io.agentscope.core.hook.SummaryChunkEvent
io.agentscope.core.hook.SummaryEvent
io.agentscope.core.hook.recorder.JsonlTraceExporter
io.agentscope.core.memory.AgentStateMemoryView
io.agentscope.core.memory.InMemoryMemory
io.agentscope.core.memory.LongTermMemory
io.agentscope.core.memory.LongTermMemoryMode
io.agentscope.core.memory.LongTermMemoryTools
io.agentscope.core.memory.Memory
io.agentscope.core.memory.StateBackedMemory
io.agentscope.core.memory.StaticLongTermMemoryHook
io.agentscope.core.rag.GenericRAGHook
io.agentscope.core.rag.Knowledge
io.agentscope.core.rag.KnowledgeRetrievalTools
io.agentscope.core.rag.RAGMode
io.agentscope.core.rag.model.Document
io.agentscope.core.rag.model.DocumentMetadata
io.agentscope.core.rag.model.RetrieveConfig
io.agentscope.core.shutdown.ShutdownSessionBinding
io.agentscope.core.tracing.NoopTracer
io.agentscope.core.tracing.Tracer
io.agentscope.core.tracing.TracerRegistry
```

---

## 2bis. 子智能体编排原语现状

**AgentScope Java 2.0.4 提供了完整的子智能体编排原语 —— 平台侧不重复造轮子。**

| 原语 | 状态 | 位置 |
|---|---|---|
| 子智能体声明 | 有（公开） | `io.agentscope.harness.agent.subagent.SubagentDeclaration` / `.Builder` |
| 声明模式 | 有 | `SubagentDeclaration.Mode`（`PRIMARY` / `SUBAGENT`） |
| 子智能体中间件 | 有 | `io.agentscope.harness.agent.middleware.SubagentsMiddleware` |
| 动态子智能体中间件 | 有 | `io.agentscope.harness.agent.middleware.DynamicSubagentsMiddleware` |
| 子智能体工厂 | 有 | `io.agentscope.harness.agent.subagent.SubagentFactory` / `DefaultAgentManager` |
| 子任务仓储 | 有 | `io.agentscope.harness.agent.subagent.task.TaskRepository` / `WorkspaceTaskRepository` |
| 团队模式 | 有 | `io.agentscope.harness.agent.team.TeamsMiddleware` / `TeamClient` / `LocalTeamClient` / `TeamContext` |
| 构建器接线入口 | 有（公开） | `HarnessAgent.Builder#subagent(...)` / `#subagents(List)` / `#taskRepository(...)` / `#teamsMode(...)` |

### 平台侧接线方式与未覆盖范围

平台的能力 `multiagent` **只使用 `HarnessAgent.Builder#subagents(List)` 这一个入口**。

原因：框架的 `HarnessAgentBuilderSupport` 装配方法（`buildDeclaredFactory` /
`buildSubagentsMiddleware` 等）是**包级静态**，平台无法直接调用；
而 `SubagentsMiddleware` 的构造器需要 `DefaultAgentManager` /
`TaskRepository` / `WorkspaceManager` / `AbstractFilesystem` 等一长串内部依赖。
平台若自行拼装中间件，就得复制框架的装配链 —— 那会在框架升级时无声分叉。

**平台本期未覆盖的框架能力**（明确不在 `multiagent` 范围内）：

| 能力 | 状态 | 原因 |
|---|---|---|
| 远程子智能体（`url()` / `headers()` / `RemoteSubagentStub`） | 未暴露 | 需鉴权、租户上下文注入与独立部署，属独立变更 |
| 团队模式（`teamsMode(...)` / `TeamsMiddleware`） | 未接入 | 需 `TeamClient` 持久化协作状态，属独立能力域 |
| 动态子智能体（`DynamicSubagentsMiddleware`） | 未接入 | 运行期增删需额外的生命周期治理；本期只支持声明式静态子智能体 |
| 递归拆分（子智能体再向下派生） | 未支持 | 本期只做一层；`maxDepth > 1` 在装配期被拒绝 |
| 子智能体派发事件的订阅 | 未接入 | 框架事件流只带**工具名与调用标识**，**不带工具入参**；平台侧改用 `onActing` 挂点取工具调用清单 |

### 子智能体留痕的接线方式

平台侧通过框架的 **`onActing` 中间件挂点**捕获子智能体派发动作，
再经 `SubAgentCallTraceBridge` 翻译为平台留痕事实。

**为什么不用框架事件流**：框架的 `ToolCallStartEvent` 只带**工具名与调用标识**，
**不带工具入参** —— 而「派了哪个子智能体」恰恰在入参里
（`agent_spawn` 的 `agent_id`）。框架的 `onActing` 挂点拿到本轮的
`ToolUseBlock` 清单（每块带完整入参），那是唯一能定位到具体子智能体的入口。

**为什么不用 `SubagentExposedEvent`**：该事件只在子智能体**对用户可见**时触发
（框架 `exposeToUser` 为真），而平台默认把子智能体设为不可见 ——
以它为留痕依据会让绝大多数派发一条留痕都不产生。

| 框架原语 | 状态 | 位置 |
|---|---|---|
| 中间件基类（`onActing` 挂点） | 有（公开） | `io.agentscope.core.middleware.MiddlewareBase` |
| 行动输入（携带工具调用清单与入参） | 有（公开） | `io.agentscope.core.middleware.ActingInput` |
| 工具调用块（携带入参） | 有（公开） | `io.agentscope.core.message.ToolUseBlock` |
| 子智能体暴露事件 | 有（公开） | `io.agentscope.core.event.SubagentExposedEvent`（**平台侧未采用**，见上） |

---

## 2ter. 沙箱文件访问的路径边界

**宿主侧与集群侧的链接语义本就不同 —— 这是部署形态决定的，不是某个后端漏了防护。**

| 后端 | 工作目录位置 | 宿主能否解析符号链接 | 链接越界的隔离承担者 |
|---|---|---|---|
| 容器化（`ContainerSandboxBackend`） | 宿主文件系统上（绑定挂载） | **能** | 平台侧的真实路径校验 |
| 编排集群（`KubernetesSandboxBackend`） | Pod 内 `emptyDir` 工作卷 | **不能**（宿主看不到那些链接） | Pod 的 `runAsNonRoot` + 工作卷边界 |

### 宿主侧的边界判定是两层

| 层 | 拦什么 | 实现 |
|---|---|---|
| **词法层** | 显式路径穿越（`../`、绝对路径、盘符形态） | `AbstractSandboxBackend.guardInsideWorkspace` —— **两个后端逐字同规则** |
| **真实路径层** | 隐式链接越界（段名合法但指向工作目录之外） | `HostDirectoryFileAccess` 的真实路径校验 —— **仅宿主侧** |

**为什么只做词法校验不够**：词法视角下 `link.txt` 就是工作目录里的一个普通文件，
而它**真实**指向哪里，词法根本看不见。只做词法校验时，
一个会话可以经链接读到**任何**会话的文件 ——
`agent-sandbox` 规格里「一个会话 SHALL NOT 访问另一个会话的沙箱文件系统」这条承诺在最常见的攻击形态下失效。

**为什么真实路径层只落在宿主侧**：真实路径解析是**宿主文件系统能力**。
集群后端的文件根本不在宿主上，在共用层加这个校验只会得到「永远不触发」的死代码 ——
那等于把两个后端之间本已显式记录的语义差异搬进共用层，重新制造**无声分叉**。

**判定口径**：

- 目标**不存在** → 放行（读不出内容，不构成越界；且不把「文件不存在」包装成技术错误）；
- 真实路径**解析不可用**（宿主不支持链接 / 无权限）→ 放行并退回词法口径
  （此时本就**没有**链接越界风险）；
- 目标真实路径**不位于**工作目录真实路径之下 → **拒绝**。

**比较必须按路径段进行**：用 `Path.startsWith` 而非字符串 `startsWith` ——
`/tmp/ws2/x` 与 `/tmp/ws` 是不同段，前者**不**位于后者之下；
字符串比较会把 `ws2` 误判为 `ws` 的子串，造成漏判。

**列举的行为是「过滤」而非「抛异常」**：沙箱内只要存在一个指向外部的链接，
若列举时抛异常就等于让「创建链接」成为打废产物投递的拒绝服务手段。
越界条目被**过滤掉**并留下告警日志；它们在**读取或投递**时仍被硬性拒绝 ——
安全边界不因此放松。

---

## 3. MCP 现状

**AgentScope Java 2.0.4 只提供 MCP 客户端，不提供 MCP 服务端。**

| 项目 | 状态 | 位置 |
|---|---|---|
| MCP 客户端管理 | 有（**包级私有**，不可跨包使用） | `io.agentscope.core.tool.McpClientManager` |
| MCP 客户端构建 | 有（公开） | `io.agentscope.core.tool.mcp.McpClientBuilder` |
| MCP 传输方式 | stdio / HTTP / SSE | `McpClientBuilder#stdioTransport` 等 |
| MCP 工具包装 | 有 | `io.agentscope.core.tool.mcp.McpTool` |
| **MCP 服务端** | **无** | —— |

harness 层提供 `ToolsConfig#setMcpServers(Map<String, McpServerConfig>)`，
但该配置的含义是「**连接到外部** MCP 服务端的连接与工具白名单」，
**不是**在本进程内托管一个 MCP 服务端。

**本项目应对**：

- 能力 `mcp.client` 由**平台自建** MCP 客户端实现
  （`agent-platform-adapter` 的 `StdioMcpClient` / `HttpMcpClient`），
  **不使用**框架的 `McpClientManager`（它包级私有，跨包不可用）。
  平台侧自己实现的原因：治理三件套（权限 → 限流 → 审计）必须收敛到
  **单一调用路径**（`McpToolGateway`），框架客户端的调用入口无法插入平台策略。
- 能力 `mcp.server` 的**服务端端点本期不实现**（属 P3，推迟至后续变更）。
  本期只做**声明识别**与**工具参数定义校验**；
  声明该能力并配置 `exposedTools` 时，装配期会得到
  **「服务端端点未实现」的可定位错误**（`McpServerNotImplementedException`），
  而非「装配成功却什么都没发生」。
  若后续实现服务端，需引入 MCP Java SDK
  （框架已传递引入 `io.modelcontextprotocol.sdk:mcp-json-jackson2:0.17.2`，
  但那是 JSON 编解码配套，不是服务端实现）。

---

## 4. 本项目对框架的依赖边界

### 4.1 模块分层

```
agent-platform-spec     ← 零框架依赖
agent-platform-spi      ← 零框架依赖（仅依赖 spec）
agent-platform-adapter  ← 唯一允许引用 io.agentscope:* 的模块
agent-platform-core     ← 禁止直接依赖 io.agentscope:*，只消费 adapter 的框架无关门面
agent-platform-runtime / server / starter  ← 依赖 core，不接触框架
```

### 4.2 隔离约定

1. **框架类型只出现在 adapter 包内**。adapter 的公开 API（`HarnessAgentFacade`、
   `AgentStateAccessor`、`HarnessAgentBuilder`、`CapabilityDegradation`、
   `AgentScopeVersions`）的签名中不含任何 `io.agentscope.*` 类型 ——
   由 `AdapterBoundaryTest` 反射扫描守护。

2. **框架句柄不出 adapter 包，且不靠类型擦除**。`HarnessAgentFacade#build()` 返回
   **平台类型** `io.github.itaudio.agentplatform.spi.capability.AgentHandle`；
   `AgentStateAccessor` 仅暴露 `conversationContext()` / `appendToContext()` / `summary()`
   三个方法 —— **没有任何返回 `Object` 的公开方法**。
   框架类型仅经 adapter **包级可见**的访问器触达，下游拿到句柄后
   **无法**调用任何框架方法 —— 隔离由**类型系统**保证，而非约定或字符串扫描。
   （历史说明：`AgentStateAccessor#tasksContext()` / `#planModeContext()`
   这两个返回 `Object` 的擦除门**已删除** —— 它们曾允许下游强转回框架类型，
   等于在隔离层上开了一道后门。工作记忆改由框架无关的
   `WorkingMemoryPort` 承载，短期记忆改由 `ShortTermMemoryPort` 承载。）

3. **SPI 上不得开擦除门**。`spi.AgentBuilder` 只声明 `name` / `sysPrompt` / `model` /
   `tool` 四个纯行为方法，**不提供任何返回 `Object` 或框架对象的方法**。
   框架构建器由 adapter 在包内经 `instanceof` + 包级访问器取得 ——
   包级可见性使 core（不在 adapter 包内）在**编译期**即被拒绝。

4. **core 的边界禁用范围是全部 `io/agentscope`**，不只是 `io/agentscope/harness`。
   core 编译期经 `adapter → harness → core` 持有 `io.agentscope.core`
   （`AgentState` / `Msg` / `MsgRole` / `Toolkit` / `AgentTool` / `ToolResultBlock` 等），
   只禁 harness 会让 core 直接引用这些类型通过检查。

5. **`HarnessAgentBuilder` 的三个读取访问器服务于「装配期可观测性」**。
   `sysPrompt()` / `name()` / `model()` 三个方法的返回值均为**纯 `String`**，
   **不引入任何框架类型** —— Task 2 的隔离保证未被破坏。
   它们的用途是让 core 侧能够断言"合成结果确实被写入了构建器"
   （框架的 `HarnessAgent.Builder` 本身不提供读取入口，
   故 adapter 自行记录一份与框架侧写入同步的副本）。
   这三个访问器**不是**框架句柄的泄露通道：下游拿到的仍只是字符串，
   无法借此调用任何框架方法。

### 4.3 调用实现对框架 API 的依赖（实测）

平台在 adapter 内实现真实调用（`FrameworkAgentInvoker`），依赖三处框架 API：

| 框架 API | 用途 | 为什么必须是它 |
|---|---|---|
| `ReActAgent#call(String, RuntimeContext)` | 驱动智能体执行 | **`CallableAgent` 接口上的所有 `call` 重载都没有 `RuntimeContext`**，只有 `ReActAgent` 自己有。`RuntimeContext` 承载 `sessionId` 与 `AgentState` —— 它是「会话间状态不串」的落点。改用不带上下文的重载，框架会落到默认状态，不同会话的短时记忆将互相可见 |
| `HarnessAgent#getAgentState()` | 取默认会话状态 | 会话标识缺失时回退到它 |
| `ReActAgent#getAgentState(String, String)` | 取指定会话状态 | 按 `(userId, sessionId)` 槽位隔离状态 |
| `Msg#getTextContent()` | 提取响应文本 | 空文本视为失败（「成功但无输出」是最容易伪装成正常的坏结果） |

**框架智能体的反查走包级可见字段**：`FrameworkAgentHandle` 的框架智能体以
**包级可见字段**承载，同包的调用实现直接读该字段。
**不走方法** —— 既有守护 `AgentStateAccessorTest` 扫描句柄的 `getDeclaredMethods()`
（含包级可见方法），要求其返回类型与参数类型均不得出现框架类型；
字段访问不在其扫描范围内，**守护不被削弱**。

### 4.4 Maven 插件的依赖边界（实测结论）

`agent-platform-maven-plugin` 因 `agent:run` 需要真正装配并驱动智能体，
新增对 `agent-platform-adapter` 与 `agent-platform-core` / `agent-platform-runtime` 的依赖。
框架栈**经 adapter 间接获得** —— 这是父 POM 既定的分层语义
「禁止直接依赖 harness，但允许经 adapter 间接获得」。

**实测结论（2026-11-14，`mvn -o validate -pl agent-platform-maven-plugin`）**：

| 场景 | 结果 |
|---|---|
| 仅有 `agent-platform-adapter` / `core` / `runtime` 依赖 | `BannedDependencies passed` —— **不误杀**。规则为 `searchTransitive=false`，只检查**直接声明**的依赖；这三个都不是 `io.agentscope:agentscope-harness` |
| 临时加一条直接依赖 `io.agentscope:agentscope-harness` | `BUILD FAILURE`：`io.agentscope:agentscope-harness:jar:2.0.4 <--- banned via the exclude/include list` —— **确实拦截** |

**为什么必须与用户工程共享同一套框架版本**：archetype 生成的工程依赖
`agent-platform-starter`（→ runtime → core → adapter），因此**本就持有 harness**。
若插件用隔离类加载器加载，会产生**类型身份分裂** ——
同一份 harness 被两个类加载器加载，跨边界强转必然失败。
另有一条更硬的理由：`ModelRegistry` 是框架的**全局静态注册表**，跨类加载器不可见，
而框架在**装配期**就要解析模型标识 —— 隔离加载在这个框架上不是「更严格的边界」，是**跑不通**。

**代价（如实记录）**：插件制品变大（框架栈进入插件类路径）。
但 Maven 插件的类加载是**惰性**的 —— `agent:validate` / `package` / `deploy`
不会加载这些类，运行期无副作用。

### 4.5 框架 API 演进风险

harness API 迭代极快（`HarnessAgent` 承载了框架侧智能体实现的绝大部分公开形态），
且 2.0.4 中已有一个能力域被**整体**弃用（hook 体系 → 中间件）、一个能力域被**整体移除**
（`rag` 包 → 应用层集成）。

**升级框架版本时必须**：

1. 重跑 `CompatibilityDocumentTest` —— 它会验证文档中的版本与弃用清单仍与新版本一致；
2. 复核 §2 的全部能力域是否新增/移除弃用项；
3. 复核 §3 的 MCP 能力面是否变化（是否已提供服务端）。

---

## 5. 文档的自动化守护

`CompatibilityDocumentTest`（位于 `agent-platform-adapter/src/test/java/.../adapter/`）执行：

| 断言 | 作用 |
|---|---|
| 版本区块中的 `agentscope-core` / `agentscope-harness` 版本 == `2.0.4` | 挡住「文档写错版本号」 |
| 版本区块 == `AgentScopeVersions#coreVersion()` / `#harnessVersion()` 运行时实际值 | 挡住「文档与实际依赖漂移」 |
| 版本区块包含全部项目侧版本锚点 | 挡住「漏写版本锚点」 |
| `deprecated` 区块 == 框架 jar 中 `forRemoval = true` 的顶层类型全集 | 挡住「文档漏写/多写弃用类型」 |
| `deprecated` 区块中每个类型在框架中确实存在且带 `forRemoval = true` | 挡住「文档写了不存在的类型」 |
| 文档包含 MCP 客户端与服务端的结论 | 固化 §3 的结论 |

**项目侧版本锚点的取值断言**（不止校验键存在，而是校验**值**）：

| 锚点 | 断言来源 | 说明 |
|---|---|---|
| `junit-jupiter` | 测试 classpath 上 `junit-jupiter-api` jar 的 manifest | **实际生效**版本，天然反映父 POM 的覆盖 |
| `assertj` | classpath 上 `assertj-core` jar 的 manifest | 实际生效版本 |
| `jackson` | classpath 上 `jackson-databind` jar 的 manifest | 实际生效版本 |
| `opentelemetry` | classpath 上 `opentelemetry-api` jar 的 manifest | 实际生效版本 |
| `java` | `Runtime.version().feature()` | 当前实际运行的 JDK 主版本 |
| `spring-boot` | 父 POM 的 `spring-boot.version` 属性 | 该 BOM 的导入版本 |
| `pgvector` | agentscope BOM 的 `pgvector.version` 属性 | 由该 BOM 托管的版本 |

> **为什么 JUnit 断言的是 classpath 上的构件版本，而不是 BOM 属性**：
> `agentscope-dependencies-bom` 内部管理的是 `junit-jupiter.version = 6.0.2`，
> 而本项目在父 POM 中**显式覆盖**为 `5.10.5`。
> 断言 BOM 属性会得出「文档写错了」的假结论；
> 断言实际生效的构件版本才是真的 —— 且一旦有人移除该覆盖，
> classpath 上的构件变成 6.0.2，测试立即失败（这正是 §1.3 警示的陷阱）。

> 文档定位**不依赖当前工作目录**：文档由 Maven 构建期从模块根目录复制到 classpath
> （见 adapter 的 `<resources>` 配置），测试从 classpath 读取；
> 版本锚点的来源同样全部是 classpath / 构件路径反推，
> 因此在任何目录布局下都能稳定工作。
