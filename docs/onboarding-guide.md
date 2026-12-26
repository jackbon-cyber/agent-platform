# 接入手册 —— 十分钟接入 17 层能力

> 面向对象：要在自己的工程里用上平台能力的开发者。
>
> **本手册只讲「怎么接」**。17 层每一层解决什么问题，看
> [17 层逐层讲解](layers/README.md)；部署上线看 [部署手册](deployment-runbook.md)；
> 写厂商适配器看 [二次开发指南](secondary-development.md)。
>
> **想一次跑通「部署 + 接入 + 调用」** —— 看
> [操作手册](operations-manual.md)，它是端到端的完整路径。

---

## 零、先记住三件事

| 事实 | 意味着 |
|---|---|
| **能力在 `agent.yaml` 里开关，不在 Java 代码里** | 改能力不用改代码、不用重新编译 |
| **未声明的能力零副作用** | 不声明 `sandbox` 就不会有任何沙箱资源开销 |
| **装配期失败 ≠ 运行期失败** | 依赖缺失、冲突、维度不匹配都在装配期报错，不会推迟到业务调用时 |

---

## 一、生成工程（1 分钟）

```bash
mvn archetype:generate \
  -DarchetypeGroupId=io.github.itaudio.agentplatform \
  -DarchetypeArtifactId=agent-platform-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DagentId=order-assistant \
  -DagentDescription="订单助手" \
  -DpackageName=io.github.itaudio.agentplatform.it.order \
  -DdefaultModel=qwen-max
```

生成结果：

```
order-assistant/
├── pom.xml                                   # 构建描述
├── README.md                                 # 工程自带的手册
└── src/main/
    ├── java/.../tools/AgentTools.java        # 业务工具骨架
    └── resources/
        ├── agent.yaml                         # ★ 智能体定义（能力开关在这）
        └── application.yml                   # 应用配置（不含任何密钥明文）
```

> 模板需要先安装到本地仓库：`cd agent-platform && mvn clean install -DskipTests`

---

## 二、打开能力开关（2 分钟）

**只改 `src/main/resources/agent.yaml` 的 `capabilities` 列表。**

模板预置了 8 项**已实现**的能力，照抄即用：

| 能力标识 | 作用 | 默认实现 | 外部依赖 |
|---|---|---|---|
| `memory.shortterm` | 会话内对话缓冲 | 进程内缓冲 | 无 |
| `memory.working` | 跨会话任务缓冲 | 进程内缓冲 | 无 |
| `rag.generic` | 通用知识检索 | 本地词形检索 | 无 |
| `skills` | 业务技能 | 读 `src/main/resources/skills` | 无 |
| `mcp.client` | 连接受管控外部工具 | 默认工厂 + 进程内审计 | 无 |
| `tracing` | 链路追踪 | 平台内置 | 无 |
| `permission` | 权限管控 | 平台内置 | 无 |
| `sandbox` | 隔离执行 | **部署侧探测**（见下） | Docker 或 K8s |

能力标识全表 15 项，拼写错会在装配期得到可定位的错误（平台不静默忽略）：

```
memory.shortterm  memory.working   memory.longterm   memory.episodic
memory.mindstate  rag.generic      rag.ontology     sandbox
skills            mcp.client       mcp.server       tracing
permission        multiagent       toolsearch
```

> `rag.ontology` 与 `toolsearch` 本期**无实现**，声明会在装配期报错。
>
> `memory.mindstate` **有实现**（`MindStateCapability`）——
> 心智状态与情景记忆分属不同层：情景记忆存「发生过的事」，
> 心智状态存「推断出的判断」。不声明则不产生任何存储与读写行为。

### 执行单元：不用声明能力，但要建表

执行单元（幂等边界、恢复、观测、审批）**不是能力开关**，它是运行期基础设施，随平台一起装配。接入时只需两件事：

1. **执行数据库迁移**（`V4` ~ `V6`，位于 `agent-platform-adapter/src/main/resources/db/migration/`）：
   - `V4` 建执行单元的五张业务表 + 发件箱 + 审批表
   - `V5` 收紧发件箱状态约束、建投递与未知态索引
   - `V6` 补齐审批门禁字段、约束，并用「待审批唯一索引」取代「一个调用一辈子一张审批单」

2. **按需接入组件**（都在 `spi` 里可直接用）：
   - `IdempotentInvocation`：把你的外部调用包起来（见二次开发指南第四章）
   - `StaleCallScanner` / `LateArrivalHandler`：恢复扫描与迟到处置
   - `ApprovalGate` + 审批存储：高危动作的执行前门禁
   - `RedactionPolicy`：想记录提示词时先过它
   - `ExecutionMetricsExporter`：把执行度量接到指标注册表（需要 Micrometer）
   - `EvalSampleFactory`：把失败的调用导出成回归样本
   - `PromptVersion`：追踪里放版本标识与摘要，而不是提示词原文

3. **需要的话开启恢复扫描**（默认关闭）：

```yaml
agent-platform:
  recovery-scan:
    enabled: true
    interval-seconds: 60
```

> **四个必须知道的边界**：
> ① 恢复扫描**默认关闭**，且只分流记审计、**不自动重放**；
> ② 平台**默认不记录提示词原文**，要记录必须显式开启并接受泄露风险；
> ③ 审批通过**不等于**可以执行两次 —— 门禁之后仍走幂等边界；
> ④ 提示词版本的内容归配置中心，平台只保存标识与摘要。

### 沙箱后端：部署侧探测，不在定义里

沙箱后端标识**不出现在 `agent.yaml`**（定义里只有策略，没有后端）。平台在装配期按可用性探测选择：

1. `docker` **daemon 可达** → 容器化后端
2. 否则 `kubectl` **集群可达** → 编排集群后端
3. 两者都不可用 → **装配期失败**，明确指出后端不可用

> 只在**声明了 `sandbox`** 时触发第 3 条。没声明沙箱的智能体完全不受影响。
>
> 探测执行只读命令（`docker version` / `kubectl version`），判定的是「后端**真的能用**」而不只是「可执行文件在 PATH 里」。Windows 上 Docker Desktop 没启动时 `docker.exe` 仍在但 daemon 连不上 —— 那种情况会被正确判为不可用。

---

## 三、写业务工具（3 分钟）

在 `AgentTools` 里加方法：

```java
@AgentTool(description = "按订单标识查询订单")
public String queryOrder(
        @Parameter(name = "orderId", type = ParameterTypes.STRING) String orderId) {
    return orderService.find(orderId).toString();
}
```

**调用契约（`agent:validate` 会逐方法检查）**：

- 方法必须是 `public` 的**实例**方法；
- **每个参数**都要标 `@Parameter`，给出参数名与参数类型；
- 参数类型只能是 `string` / `integer` / `number` / `boolean` / `object` / `array`；
- `@AgentTool` 标识（缺省取方法名）必须与 `agent.yaml` 里 `tools[].id` 对得上 —— **对不上时这个工具在运行期永远不会被调用**。

改完同步 `agent.yaml` 的 `tools` 段：

```yaml
tools:
  - id: query-order          # ← 与 @AgentTool 标识一致
    permissionPolicy: ALLOW
    config:
      topK: 5
```

---

## 四、校验并本地跑（2 分钟）

```bash
# ① 编译并跑单测
mvn clean test

# ② 校验智能体定义（结构、能力标识、工具签名）
mvn agent:validate

# ③ 本地跑一次
mvn agent:run -Dagent.input="帮我查一下订单 order-42"
```

> **顺序很重要**：`agent:validate` 与 `agent:package` 都以 `target/classes` 作为工具类来源。
> **不先编译，工程里就没有工具类字节码** —— 校验会「零工具类通过」（假绿），打包会产出空的 `lib/`。
> 正确顺序是 **先 `compile`，再 `validate`，再 `package`**。

`agent:run` 需要模型凭据（框架在**装配期**就解析模型标识）：

```bash
export OPENAI_API_KEY=sk-xxx       # 或你所用厂商的对应变量
export OPENAI_BASE_URL=https://your-endpoint/v1
```

---

## 五、接入已有工程（不想用 archetype）

不想生成新工程、想在已有工程里接入，两步：

**① 加依赖**（`agent-platform-starter` 会自动装配能力与运行时装配入口）：

```xml
<dependency>
    <groupId>io.github.itaudio.agentplatform</groupId>
    <artifactId>agent-platform-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

**② 把 `agent.yaml` 放进 `src/main/resources/`**，然后在配置里指位置：

```yaml
agent:
  platform:
    spec-file: src/main/resources/agent.yaml
    base-url: https://agent-platform.internal
    token-env: AGENT_PLATFORM_TOKEN      # ← 写变量名，不写 token 值
    default-tenant: default
```

> **凭据一律不写进配置文件** —— 只写环境变量名，值由运行环境提供。这样配置文件可以安全提交到版本库。
>
> `token-env` 指定的环境变量在**装配期**就要存在 —— 框架在装配期就解析模型与平台地址，缺凭据会在装配期失败并指名缺哪个变量。

---

## 六、换掉某一层的实现（端口机制）

### 现状说明（请先读这段）

平台的**端口契约**（`spi`）、**实现**（`adapter`）、**解析**（`core`）三段式已完整落地，
**15 个端口共 36 个实现**，每个实现都跑过对应端口的**契约测试**。

**端口解析已接入生产装配路径** —— `starter` / `server` 启动时会把
**部署配置**（`agent-platform.ports.*`）装配成端口实现 Bean，
并把「端口 → 实现」的选型结果记进装配快照。

**两条部署路径共用同一份实现**：

| 部署形态 | 装配路径 |
|---|---|
| 平台自身部署 | `agent-platform-server` |
| 业务工程嵌入 | `agent-platform-starter` |

同一个 `agent.yaml` 在两种形态下连同一个后端 ——
不会因为「跑在平台上还是嵌在业务里」而漂移。

### 怎么换实现：部署配置驱动

**后端选择来自部署配置，不来自智能体定义。** 同一个 `agent.yaml`，
在不同环境连不同的库 —— 这是配置驱动的意义。
在应用的配置文件（`application.yml`）里写：

```yaml
agent-platform:
  ports:
    message-bus:
      implementation: message.bus.kafka
      options:
        message.bus.kafka:
          bootstrap-servers: kafka-1:9092,kafka-2:9092
    knowledge-retriever:
      implementation: knowledge.retriever.pgvector
      options:
        knowledge.retriever.pgvector:
          jdbc-url: jdbc:postgresql://pg:5432/vectors
          vector-dimension: "1024"
```

**三个要点**：

1. **键名是端口标识**：YAML 里写 `message-bus`，端口标识是 `message.bus` ——
   点号转横线。同理 `knowledge-retriever` ↔ `knowledge.retriever`。
2. **implementation 是实现标识**，取自下面的「端口与实现全表」。
3. **options 按实现标识分桶** —— 不同实现的参数名不同，
   分桶写才不会串味：`options[实现标识][参数名]`。

**参数名**：每个实现需要的参数定义在
`agent-platform-core` 的 `PortImplementationCatalog` 里 —— 常量 `PARAM_*` 就是它们
（如 `PARAM_BASE_URI`、`PARAM_BOOTSTRAP_SERVERS`、`PARAM_JDBC_URL`、`PARAM_VECTOR_DIMENSION`）。

### 两种配置写法，选一种

| 写法 | 位置 | 用途 |
|---|---|---|
| **部署配置**（推荐） | `application.yml` 的 `agent-platform.ports.*` | 换环境连不同后端 |
| **定义声明** | `agent.yaml` 的 `integrations[].ports` | 某个智能体特有的选择 |

**优先级：部署配置 > 定义声明 > 默认实现 > 降级实现。**

定义声明的写法：

```yaml
integrations:
  - id: crm-primary
    type: mcp
    endpoint: https://mcp.example.com/crm
    ports:
      - portId: message.bus
        implementationId: message.bus.kafka
        options:
          requiredCapability:
            transactional: "true"
```

`options.requiredCapability` 是**能力要求** —— 装配期就比对，不满足直接失败。
向量维度这类要求必须写清楚：1024 维的向量库接不了 768 维的查询。

### 配置没写会怎样

| 情况 | 结果 |
|---|---|
| 没写任何配置 | 用该端口优先级最高的**非降级**实现 |
| 点名的实现不在注册表里 | **装配失败**，消息含端口标识与实现标识 |
| 点名的实现缺必需参数 | **装配失败**，消息列出缺哪个参数 |
| 点名的实现依赖不可用 | 切到**降级实现**，快照标记 `degraded=true` |

**降级不是静默的** —— 装配快照会记下每个端口的落点与是否降级。
「为什么这次装配用的是内存消息总线而不是 Kafka」，
看快照就有答案，不用翻日志。

### 端口选中的实现，怎么真正落到能力上（能力侧桥接）

**这一节回答的是「配置选中了，它就一定生效吗」。**

装配期有一条**能力侧桥接**（Capability-side Bridge）链路，
它把「端口解析出的实现」接到「能力实际使用的注册表」上：

```
部署配置 agent-platform.ports.*   →   端口解析（选出实现）
                                     ↓
                              能力侧桥接（写进能力侧的注册表）
                                     ↓
                              能力运行期真的调用到那个实现
```

**为什么需要最后这一步**：
能力配置 `rag.generic.provider` 的取值域是**封闭枚举**
（`http-retrieval` / `local-lexical` / `in-memory` / `default`），
端口实现标识（`knowledge.retriever.pgvector`）**写不进去**。

于是正确的语义不是「让用户去改能力配置」，
而是「**部署级选定的后端，成为能力配置里 `default` 这个中性槽位的实际所指**」：
智能体定义里写的仍是 `provider: default`（中性表述），
而运行期实际用的是部署侧选定的实现。

**已接通的端口与它们的能力侧落点**：

| 端口标识 | 能力侧落点 | 承接的能力 |
|---|---|---|
| `knowledge.retriever` | 知识检索后端注册表 | `rag.generic` |
| `memory.semantic` | 长期记忆存储注册表 | `memory.longterm` |
| `orchestration.mcp` | MCP 工具调用器注册表 | `mcp.client` |
| `security.threat` | 技能安全扫描器注册表 | `skills` |
| `model.provider` | 框架模型注册表 | 模型执行路径 |

**其余 10 个端口在能力层没有落点** —— 它们供评测流程、部署编排、
配置中心等**非智能体运行期**路径使用，不是缺陷。

**怎么确认配置真的生效了**：

装配快照的 `portBindings` 段记录了「接到了哪里」：

```json
{
  "portResolutions": [
    {"portId": "knowledge.retriever", "implementationId": "knowledge.retriever.pgvector"}
  ],
  "portBindings": [
    {
      "portId": "knowledge.retriever",
      "implementationId": "knowledge.retriever.pgvector",
      "capabilityId": "rag.generic",
      "bindingTarget": "知识检索后端注册表"
    }
  ]
}
```

两段合起来才回答了完整的问题：
**「用了哪个实现」**（`portResolutions`）+ **「它进了哪个能力」**（`portBindings`）。

**排查「我明明配了怎么没用上」的顺序**：

1. 看快照 `portResolutions` —— 端口解析选中的是不是你配的那个？
2. 看快照 `portBindings` —— 绑到了哪个能力侧落点？空的话说明该端口在能力层无落点。
3. 看能力配置 —— `rag.generic.provider` 写的是 `default`（中性表述）吗？
   写成别的具名值会**绕过**端口选中的实现。

### 端口与实现全表（供选型参考）

| 端口标识 | 可用实现 |
|---|---|
| `message.bus` | `in-memory`（降级）· `file` · `kafka` · `rocketmq` |
| `knowledge.retriever` | `in-memory` · `local-lexical` · `http` · `pgvector` · `chroma` |
| `memory.semantic` | `in-memory` · `mem0` · `pgvector` |
| `model.provider` | `http` · `fixed`（降级） |
| `intent.resolver` | `rule` · `fallback`（降级） |
| `orchestration.skill` | `in-memory` · `fallback`（降级） |
| `orchestration.subagent` | `in-process` · `fallback`（降级） |
| `orchestration.mcp` | `invoker` · `fallback`（降级） |
| `config.source` | `file` · `http` |
| `config.registry` | `local` · `http` |
| `security.threat` | `local` · `http` |
| `eval.dataset` | `local` · `file` |
| `eval.judge` | `rule` · `http` |
| `audit.sink` | `local` · `file` |
| `metrics.source` | `local` · `prometheus` |

### 选型时必须知道的四条

1. **降级实现必须存在**：每个端口至少有一个降级实现。依赖不可用时平台切到降级实现而非直接失败。
2. **降级必须显式可见**：装配快照记录哪些端口降级了、为什么；运行期有按端口维度的降级指标。**静默降级比直接失败更危险。**
3. **能力必须如实声明**：例如向量维度。装配期就比对，不匹配直接失败 —— 运行期才发现的代价太高。
4. **新增实现必须通过契约测试**，且要加进该端口契约测试的参数清单。只写实现不加进清单，门禁不会拦它。

### 契约测试门禁怎么用

```java
PortContractGate gate = new PortContractGate();
DefaultPortRegistry registry = new DefaultPortRegistry(gate);

// 契约测试跑完后登记「我验证了哪些实现」
gate.markVerified("message.bus", "message.bus.kafka");

// 装配期：未通过契约测试的实现不得进入装配
PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);
```

门禁只管「**这次要用的**实现是否可信」—— 注册表里为将来准备的备用适配器不会阻塞当前发布。

---

## 七、多智能体（可选）

在 `agent.yaml` 里加 `subAgents` 段并启用 `multiagent` 能力：

```yaml
capabilities:
  - id: multiagent
    # ...

subAgents:
  - name: order-checker
    description: 负责核对订单状态与发货进度的子智能体
    ref: order-checker@1.0.0
    capabilities:
      - memory.shortterm
    tools:
      - query-order
    exposeToUser: false
    maxIters: 5
```

> **权限只能收紧**：`tools` 清单必须是父级 `tools` 段已知工具的**子集**。
> 声明了父级没有的工具会在装配期被拒绝并指明具体工具名。

---

## 八、发布到平台

```bash
# 打包智能体制品（定义文件 + 工具类产物 + 技能资源 + 描述清单）
mvn agent:package
# 产物在 target/agent-package/

# 发布（需平台凭据）
mvn agent:deploy
```

`agent:deploy` 的凭据从**环境变量**读取：`<SERVER_ID>_USERNAME` / `<SERVER_ID>_PASSWORD`，
平台令牌从 `platform.tokenEnv` 指定的变量读取。缺任何一项，发布会在**推送之前**失败 ——
这是「凭据缺失即拒绝发布」这条契约要的行为。

发布后平台注册中心里会登记该智能体版本，**登记版本以 Maven 工程 version 为准**（不是定义里的 `metadata.version`）——
否则注册中心会指向制品仓库里根本不存在的版本。

---

## 九、常见坑

| 现象 | 原因 | 处理 |
|---|---|---|
| 装配报「能力未注册」 | 用了 `withAdapterBuilder()` 单一路径 | 用 `DefaultCapabilityWiring.registerInto` 注册默认能力 |
| 装配报「装配未接入端口注册表」 | 自建装配路径没挂载端口注册表 | 用 Starter 自动配置，或手工把 `DefaultPortRegistry` 传给 `DefaultCapabilityRegistry` |
| 装配报「端口实现未注册」 | 配置里的实现标识拼错了 | 对照 §六的「端口与实现全表」核对标识 |
| 装配报「缺少必需参数」 | 实现的依赖参数没配全 | 按报错列出的参数名补 `options` |
| `agent:validate` 报「零工具类通过」 | 没先 `compile` | 先 `mvn clean compile` 再校验 |
| 工具运行期永远不被调用 | `@AgentTool` 标识与 `agent.yaml` 的 `tools[].id` 对不上 | 两边改成一致 |
| 装配报「向量维度不匹配」 | 实现声明的维度与定义要求不符 | 对齐 `PortCapability.VECTOR_DIMENSION` |
| 装配报「能力 X 依赖的能力 Y 缺失」 | 依赖能力没声明 | 在 `capabilities` 里补上 Y |
| 沙箱装配失败 | Docker daemon 与 K8s 集群都不可达 | 启动 Docker 服务，或检查 kubeconfig |
| 改了 pom 依赖方向后构建失败 | Enforcer 或分层守护拦住了 | 这是预期行为 —— 依赖方向是硬约束 |
| `mvn agent:run` 报缺凭据 | 装配期就解析模型标识 | 先导出模型厂商的环境变量 |

---

## 相关文档

- [17 层逐层讲解](layers/README.md) —— 每层解决什么问题、职责边界、怎么改
- [二次开发指南](secondary-development.md) —— 怎么写厂商实现、怎么接自有数据源
- [部署手册](deployment-runbook.md) —— 怎么部署上线
- [已知限制清单](known-limitations.md) —— 本期不覆盖什么
- [架构方案 §A.0](agent-platform/AI原生应用17层架构落地方案.md) —— 分层 ≠ 部署单元
