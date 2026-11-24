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
  -DarchetypeGroupId=com.company.bj.agent \
  -DarchetypeArtifactId=agent-platform-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DagentId=order-assistant \
  -DagentDescription="订单助手" \
  -DpackageName=com.company.bj.agent.it.order \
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

能力标识全表 14 项，拼写错会在装配期得到可定位的错误（平台不静默忽略）：

```
memory.shortterm  memory.working   memory.longterm   memory.episodic
rag.generic       rag.ontology     sandbox           skills
mcp.client        mcp.server       tracing           permission
multiagent        toolsearch
```

> `rag.ontology` 与 `toolsearch` 本期**无实现**，声明会在装配期报错。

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
    <groupId>com.company.bj.agent</groupId>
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

但**端口解析目前未接入生产装配路径** —— `starter` / `server` 的能力注册表
只注册了能力，没有挂载端口注册表。因此：

> 在 `agent.yaml` 里写 `integrations[].ports` 点名实现，当前会得到装配期失败：
> 「定义声明了端口选择，但装配未接入端口注册表」。
>
> 这**不是你的配置写错了** —— 是平台侧的接线还没做完。
> 平台选择「明确失败」而不是「静默忽略」，正是为了不让这个问题变成谜题。

因此现阶段的换实现方式是**改代码而不是改配置**：在 `adapter` 里新增实现，
然后在装配侧把它注册为该端口的默认实现（见
[二次开发指南 §一](secondary-development.md)）。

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
| 装配报「定义声明了端口选择，但装配未接入端口注册表」 | 生产路径尚未挂载端口注册表 | 改代码注册实现（见 §六）；这是平台侧待接线项 |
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
