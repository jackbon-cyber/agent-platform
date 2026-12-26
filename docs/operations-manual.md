# 操作手册 —— 从零跑通：部署平台 → 接入 AI Agent → 上线

> **这份手册给谁看**：第一次接触这套平台、想亲手把它跑起来并在上面接一个自己的 AI Agent 的开发者与运维。
>
> **怎么用**：按顺序做，每一节末尾都有「本节做完了应该看到什么」。
> 全部走完约 **40 分钟**（不含拉镜像的时间）。
>
> **三条路线，先选一条**：

| 你的目标 | 走哪条 | 耗时 |
|---|---|---|
| 我想**最快看到平台跑起来** | 路线 A：Docker Compose 一键起 | 10 分钟 |
| 我要**在自己的 Java 工程里接一个智能体** | 路线 B：Starter 嵌入式（**推荐**，本文主线） | 20 分钟 |
| 我要**给智能体接真实数据源**（知识库 / 记忆） | 路线 C：加 pgvector 与 Mem0 | +30 分钟 |

> 三条路线**互不冲突**，可以先后都走。路线 B 是主线，A 是它的可选前置，C 是它的增强。

---

## 目录

- [第 0 步：准备环境](#第-0-步准备环境)
- [路线 A：把平台跑起来](#路线-a把平台跑起来)
- [路线 B：接入一个自己的 AI Agent（主线）](#路线-b接入一个自己的-ai-agent主线)
- [路线 C：接真实知识库与长期记忆](#路线-c接真实知识库与长期记忆)
- [路线 D：运维执行单元（副作用、恢复、观测、审批）](#路线-d运维执行单元副作用恢复观测审批)
- [对接方式速查表](#对接方式速查表)
- [常见问题](#常见问题)
- [下一站](#下一站)

---

## 第 0 步：准备环境

### 0.1 需要什么

| 项 | 要求 | 检查命令 |
|---|---|---|
| JDK | 21 | `java -version` |
| Maven | 3.9+ | `mvn -v` |
| Docker | 24+ 与 Compose v2 | `docker compose version` |
| 内存 | 至少 4 GB（跑容器型测试建议 8 GB） | — |
| 端口 | 8080 / 8081 / 5432 / 6379 / 5672 / 15672 未被占用 | — |

> **模型凭据**：平台在**装配期**就要解析模型标识，
> 所以凭据缺失是**启动期失败**，不是运行期才报错。
> 本地跑不需要真实厂商账号 —— 平台自带 `fixed` 降级模型实现，
> 见 §B.4。

### 0.2 先把平台装进本地仓库

后面所有步骤都依赖平台构件在本地 Maven 仓库里。

```bash
cd agent-platform
mvn clean install -DskipTests
```

**做完了应该看到**：`BUILD SUCCESS`，且本地仓库里出现 `io/github/itaudio/agentplatform/agent-platform-starter/0.1.0-SNAPSHOT/`。

---

## 路线 A：把平台跑起来

> 适合：想先看看平台长什么样、跑通一个完整的服务端。

### A.1 一条命令

```bash
cd agent-platform/agent-platform-bi/docker
docker compose up -d
```

编排文件用 `depends_on: condition: service_healthy` 把启动顺序写死：

```
postgres ─┐
redis    ─┼─→ platform ─→ bi
rabbitmq ─┘
```

> **首次会先拉基础镜像**（`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`），
> 网络慢可能要几十分钟 —— **它在下载镜像，不是在编译**。
> 后续构建很快：构建上下文约 6 MB。

### A.2 验证

```bash
# ① 平台健康
curl http://localhost:8080/actuator/health
# {"status":"UP", ...}

# ② BI 示范应用健康（注意：不是 actuator）
curl http://localhost:8081/api/bi/health
# {"status":"UP","caliberVersion":"..."}
```

> **为什么 BI 用 `/api/bi/health` 而不是 actuator**：
> BI 模块只依赖 `spring-boot-starter-web`，**没有 actuator starter** ——
> 探测 actuator 端点必然 404，会把「服务正常」误报成「服务不可用」。
> 而 `/api/bi/health` 会返回口径版本，顺带验证了「本体加载成功」。

### A.3 平台提供的 HTTP 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/v1/agents` | 发布智能体版本（登记到注册中心） |
| `GET` | `/api/v1/agents/{name}/current` | 当前生效版本；无生效版本时返回 404 |
| `GET` | `/api/v1/agents/{name}/versions` | 版本列表 |
| `GET` | `/api/v1/agents/visible` | 可见的智能体名称列表 |
| `POST` | `/api/v1/agents/{name}/rollback` | 回滚到指定版本 |
| `POST` | `/api/v1/agents/{name}/archive` | 归档版本 |
| `POST` | `/api/v1/agents/{name}/shares` | 建立共享关系 |
| `POST` | `/api/v1/sessions` | 创建会话 |
| `GET` | `/api/v1/sessions/{sessionId}` | 查询会话 |
| `POST` | `/api/v1/sessions/{sessionId}/resume` | 续用会话 |
| `POST` | `/api/v1/sessions/{sessionId}/terminate` | 终止会话 |
| `GET` | `/api/v1/sessions/{sessionId}/events` | 会话事件列表 |
| `GET` | `/api/v1/audit?actor=&target=&action=&from=&to=` | 审计事件检索（按时间升序） |
| `POST` | `/api/v1/credentials` | 登记凭据（服务端立即加密存储） |
| `GET` | `/api/v1/credentials` | 凭据元信息列表 |
| `GET` | `/api/v1/credentials/{name}` | 凭据元信息 |
| `POST` | `/api/v1/credentials/{name}/rotate` | 轮换凭据 |
| `GET` | `/api/v1/deployment/topology` | 部署拓扑（层 → 部署单元的归属） |
| `GET` | `/actuator/health` | 健康检查 |

> **凭据登记接口接收明文，但服务端立即加密存储** ——
> 明文不落库、不进日志、不进审计。
>
> 审计查询参数里 `action` 是枚举（不是自由字符串），
> `from` / `to` 用 ISO 日期时间格式（`2026-01-01T00:00:00Z`）。

### A.4 收尾

```bash
cd agent-platform/agent-platform-bi/docker
docker compose down -v          # ⚠️ 删卷，数据回到初始状态
```

> `down -v` 会**删除数据卷**。演示数据可重复灌，但你自己写进库的数据会没。

**本节做完了应该看到**：两个 `curl` 都返回 `status: UP`，`docker compose ps` 里所有服务都是 `healthy`。

---

## 路线 B：接入一个自己的 AI Agent（主线）

> 适合：要在自己的 Java 工程里用上平台能力。
> 这条路线**不依赖 Docker** —— 平台以 Starter 的形式嵌进你的工程。

### B.1 三种接入方式，先选一个

| 方式 | 适合 | 代价 |
|---|---|---|
| **① 生成新工程**（Archetype） | 从零开始做智能体 | 最省心，模板开箱即用 |
| **② 接入已有工程**（Starter） | 你已经有 Spring Boot 工程 | 加一个依赖 + 一份 YAML |
| **③ 纯 SDK 调用** | 你要完全控制装配 | 自己写 `AgentAssembler` + `AgentRuntime` |

> **推荐从 ② 开始** —— 你已有的工程不用动结构。
> 想看完整骨架再回头看 ①。

---

### B.2 方式 ②：接入已有工程

#### 第 1 步：加依赖

```xml
<dependency>
    <groupId>io.github.itaudio.agentplatform</groupId>
    <artifactId>agent-platform-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

`agent-platform-starter` 会自动装配能力与运行时装配入口 ——
**无需写任何 `@Bean`**，`AgentRuntime`（运行时装配入口）与
`SessionManager`（会话管理）即已就绪。

> 全部 Bean 都带 `@ConditionalOnMissingBean`：
> 你自己定义了同名 Bean 时，平台的默认实现**让位** ——
> 可以逐个替换默认装配，而不必整体禁用自动配置。

#### 第 2 步：放定义文件

把 `agent.yaml` 放进 `src/main/resources/`，然后在 `application.yml` 里指位置：

```yaml
agent:
  platform:
    spec-file: src/main/resources/agent.yaml
    base-url: https://agent-platform.internal
    token-env: AGENT_PLATFORM_TOKEN      # ← 写变量名，不写 token 值
    default-tenant: default
```

> **凭据一律不写进配置文件** —— 只写环境变量名，值由运行环境提供。
> 这样配置文件可以安全提交到版本库。
>
> `token-env` 指定的环境变量在**装配期**就要存在 ——
> 框架在装配期就解析模型与平台地址，缺凭据会在装配期失败并指名缺哪个变量。

#### 第 3 步：写业务工具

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
- `@AgentTool` 标识（缺省取方法名）必须与 `agent.yaml` 里 `tools[].id` 对得上 ——
  **对不上时这个工具在运行期永远不会被调用**。

同步 `agent.yaml` 的 `tools` 段：

```yaml
tools:
  - id: query-order          # ← 与 @AgentTool 标识一致
    permissionPolicy: ALLOW
    config:
      topK: 5
```

#### 第 4 步：打开能力开关

**只改 `agent.yaml` 的 `capabilities` 列表** —— 不用改任何 Java 代码。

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

**沙箱后端：部署侧探测，不在定义里。**
沙箱后端标识**不出现在 `agent.yaml`**（定义里只有策略，没有后端）。
平台在装配期按可用性探测选择：

1. `docker` **daemon 可达** → 容器化后端
2. 否则 `kubectl` **集群可达** → 编排集群后端
3. 两者都不可用 → **装配期失败**，明确指出后端不可用

> 只在**声明了 `sandbox`** 时触发第 3 条。没声明沙箱的智能体完全不受影响。
> 探测执行只读命令（`docker version` / `kubectl version`），判定的是
> 「后端**真的能用**」而不只是「可执行文件在 PATH 里」。

#### 第 5 步：调用智能体

`AgentRuntime` 是**运行时装配入口** —— 注入它即可调用：

```java
@Service
public class OrderAssistant {

    /** 运行时装配入口。 */
    private final AgentRuntime runtime;

    public OrderAssistant(AgentRuntime runtime) {
        this.runtime = runtime;
    }

    /**
     * 调用智能体。
     *
     * @param sessionId 会话标识
     * @param input     用户输入
     * @return 调用结果
     */
    public String ask(String sessionId, String input) {
        AgentInvoker.InvocationResult result =
                runtime.invoke("order-assistant", "1.0.0", sessionId, input);
        if (!result.success()) {
            throw new IllegalStateException("智能体调用失败: " + result.output());
        }
        return result.output();
    }
}
```

**如果你的工程只有一个主智能体**，可以用 `DefaultAgent` 免掉每次重复写名称与版本：

```yaml
agent-platform:
  agent-name: order-assistant
  agent-version: 1.0.0
```

```java
DefaultAgent defaultAgent;   // 自动装配
runtime.invoke(defaultAgent.agentName(), defaultAgent.agentVersion(), sessionId, input);
```

> 版本留空时取「当前生效版本」—— 由注册中心决定，
> 所以回滚后无需改调用方代码。

#### 第 6 步：起服务，验证

```bash
mvn clean compile
mvn spring-boot:run
```

然后**在你自己的业务接口里**调用 —— 平台不替你暴露 HTTP 端点（见 §「对接方式速查表」的缺口说明）。

```java
@PostMapping("/ask")
public Map<String, String> ask(@RequestBody AskRequest request) {
    String answer = orderAssistant.ask(request.sessionId(), request.input());
    return Map.of("answer", answer);
}
```

```bash
curl -X POST http://localhost:8080/ask \
  -H "Content-Type: application/json" \
  -d '{"sessionId":"s-1","input":"帮我查一下订单 order-42"}'
```

> **`/ask` 是你自己的接口**，不是平台提供的 —— 平台只提供执行能力
> （`AgentRuntime.invoke`），HTTP 这一层归你的应用。

**本节做完了应该看到**：调用返回订单信息；`agent.yaml` 里加一项能力后重启，
新能力生效而**没有改过任何 Java 代码**。

---

### B.3 方式 ①：生成新工程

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

生成后按 §B.2 的「第 3～6 步」继续。

---

### B.4 校验、运行与打包（四个 Maven goal）

| Goal | 作用 | 何时用 |
|---|---|---|
| `agent:validate` | 校验定义结构、能力标识、工具签名 | 每次改完 `agent.yaml` 或工具类 |
| `agent:run` | 本地跑一次调用 | 开发期快速验证 |
| `agent:package` | 产出制品包 | 交付 / 发布前 |
| `agent:deploy` | 发布到平台注册中心 + 制品仓库 | 交付 |

```bash
# ① 编译（**必须先做**）
mvn clean compile

# ② 校验智能体定义
mvn agent:validate

# ③ 本地跑一次
mvn agent:run -Dagent.input="帮我查一下订单 order-42"

# ④ 打包
mvn agent:package
```

> **顺序很重要**：`agent:validate` 与 `agent:package` 都以 `target/classes`
> 作为工具类来源。**不先编译，工程里就没有工具类字节码** ——
> 校验会「零工具类通过」（假绿），打包会产出空的 `lib/`。
> 正确顺序是 **先 `compile`，再 `validate`，再 `package`**。

`agent:run` 的可调参数：

| 参数 | 默认值 | 说明 |
|---|---|---|
| `agent.specFile` | `src/main/resources/agent.yaml` | 定义文件路径 |
| `agent.input` | 无 | 本次输入文本 |
| `agent.sessionId` | `agent-run-local` | 会话标识 |
| `agent.timeoutSeconds` | `60` | 调用超时秒数 |

**模型凭据怎么配** —— 框架在**装配期**就解析模型标识
（`HarnessAgent.Builder.model(String)` → `ModelRegistry.resolve`），
解析不到就直接抛「模型未找到」，**不会推迟到调用期**。

### 模型标识必须带厂商前缀

平台把定义里的 `model.model` 传给框架（`DefaultCapabilityRegistry.applyIdentity`），
框架据此在**厂商提供方**里匹配 —— 而每个厂商提供方的匹配规则都是
`<厂商>:.+`（如 `openai:.+`、`dashscope:.+`）。

**平台会自动补前缀**：若 `model.model` 没带前缀，平台按 `model.provider` 补成
`<provider>:<model>`。

```yaml
model:
  provider: openai
  model: gpt-4.1              # ← 可以不带前缀，平台补成 openai:gpt-4.1
  parameters:
    temperature: 0.2
    maxTokens: 4096
```

> **已带前缀时以你写的为准**，平台不重复拼接 ——
> 否则「声明的厂商」与「实际用的厂商」会静默不一致。
> 想用非 `provider` 声明的厂商，就显式写全：`model: dashscope:qwen-max`。

补全之后各厂商读取的环境变量：

| `model.provider` | 补全后的标识 | 读取的环境变量 |
|---|---|---|
| `openai` | `openai:gpt-4.1` | `OPENAI_API_KEY` |
| `dashscope` | `dashscope:qwen-max` | `DASHSCOPE_API_KEY` |
| `deepseek` | `deepseek:deepseek-chat` | 对应厂商变量 |
| `kimi` | `kimi:moonshot-v1-8k` | 对应厂商变量 |

```bash
export OPENAI_API_KEY=sk-xxx
```

> **base URL 不走环境变量** —— 它由框架的 `ModelCreationContext` 提供，
> 默认取厂商官方地址（`https://api.openai.com/v1` 等）。
> 若要指向私有网关或本地代理，需要在**代码侧**构造
> `ModelCreationContext` 并用 `ModelRegistry.resolve(name, context)` 解析。
>
> **「不接真实厂商」怎么做**：框架的 `ModelRegistry.register(name, model)`
> 允许注册**任意命名**的模型 —— 注册一个自建实现即可，
> 不需要任何厂商凭据。平台自己的 e2e 测试就是这么做的
> （注册 `openai:e2e-test-model` 替身）。
>
> **平台的「降级模型」现在接上了**：
> 平台在 `model.provider` 端口下有生产实现（`HttpModelProvider`，
> 可配 base URL 与 `Authorization` 头）与降级实现
> （`FixedResponseModelProvider`，声明 `degraded=true`）。
> 装配期若选中了 `model.provider` 端口，
> 平台会把它们接到智能体的执行路径上 ——
> 模型服务不可用时返回**降级响应**而不是直接失败。
> 详见 [已知限制清单](known-limitations.md)。

**本节做完了应该看到**：`mvn agent:run -Dagent.input="..."` 输出模型的真实回应。

---

### B.5 方式 ③：发布到平台（制品 → 注册中心 → 调用）

这是**完整的交付链路**，平台自己有一条端到端测试覆盖它。

#### 第 1 步：写脚手架配置契约

`agent:deploy` 读的是 **`agent-platform-config.json`**（JSON，不是 YAML）——
它是「脚手架配置向导」的产物契约。

放在**工程根目录**（插件从 pom 所在目录逐级向上找），
或用环境变量 `AGENT_PLATFORM_CONFIG` 指向它的绝对路径。

```json
{
  "organization": {
    "name": "你的组织名",
    "shortName": "org",
    "domain": "io.github.itaudio",
    "product": "agent"
  },
  "coordinates": {
    "groupId": "io.github.itaudio.agentplatform.it",
    "artifactIdPrefix": "order-assistant",
    "version": "0.1.0-SNAPSHOT",
    "packageRoot": "io.github.itaudio.agentplatform.it.order"
  },
  "nexus": {
    "enabled": true,
    "url": "http://localhost:8081/repository/maven-releases/",
    "snapshotUrl": "http://localhost:8081/repository/maven-snapshots/",
    "serverId": "local"
  },
  "platform": {
    "baseUrl": "http://localhost:8080",
    "defaultModel": "qwen-max",
    "defaultTenant": "default",
    "tokenEnv": "AGENT_PLATFORM_TOKEN"
  }
}
```

> **凭据绝不进这个文件** —— 它只承载**引用**：
> `platform.tokenEnv` 是**环境变量名**，`nexus.serverId` 是
> `~/.m2/settings.xml` 里的 `<server><id>`。
> 这样配置文件可以安全提交到版本库。
>
> **未知字段会报错**（不是静默忽略）—— 写错字段名会明确失败并列出可用字段。

#### 第 2 步：提供凭据

`agent:deploy` 的凭据从**两个来源**读取，**环境变量优先**：

| 用途 | 来源 | 变量名 |
|---|---|---|
| 制品仓库账号密码 | 环境变量 | `<serverId>_USERNAME` / `<serverId>_PASSWORD` |
| 制品仓库账号密码（备选） | `~/.m2/settings.xml` 的 `<server>` | 由 `nexus.serverId` 指向 |
| 平台令牌 | 环境变量 | `platform.tokenEnv` 指向的变量 |

```bash
export LOCAL_USERNAME=e2e
export LOCAL_PASSWORD=e2e-local-password
export AGENT_PLATFORM_TOKEN=e2e-local-token
```

> 平台令牌**只**从环境变量读取 —— 平台不参与制品仓库的 server 配置体系，
> 没有 server 配置这条退路。
>
> 少了任何一项，发布都会在**推送之前**失败 ——
> 那正是「凭据缺失即拒绝发布」这条契约要的行为。
> 失败时也会明确说明「未向任何制品仓库推送，也未在平台注册中心登记任何条目」。


#### 第 3 步：发布

```bash
mvn clean compile
mvn agent:validate
mvn agent:package
mvn agent:deploy
```

产物：

```
target/agent-package/
├── agent.yaml        # 定义文件
├── lib/              # 工具类字节码（按包路径组织）
├── skills/           # 技能资源（有 skills 目录时才有）
└── manifest.json     # 描述清单：坐标、能力集合、框架版本、依赖、集成声明与内容校验值
```

> 清单用**固定字段顺序**序列化 —— 同一份清单两次序列化得到**逐字相同**的文本，
> 这让「内容校验值随内容变化」的断言有意义。

#### 第 4 步：确认平台已登记

```bash
# 当前生效版本
curl http://localhost:8080/api/v1/agents/order-assistant/current

# 全部版本
curl http://localhost:8080/api/v1/agents/order-assistant/versions
```

> **登记的版本以 Maven 工程的 version 为准**，不是定义里的 `metadata.version` ——
> 否则注册中心会指向一个在制品仓库里根本不存在的版本（"指向空处的登记条目"）。

#### 第 5 步：调用已发布的智能体

```java
AgentRuntime runtime = ...;   // 运行时装配入口
AgentInvoker.InvocationResult result =
        runtime.invoke("order-assistant", "1.0.0-SNAPSHOT", "session-1", "order-42");
```

调用时装配会**真的执行已发布制品里的那个工具类** ——
字节码来自制品包，不是本地重新编译的。

**本节做完了应该看到**：注册中心里有这个版本；调用返回工具的真实输出。

---

## 路线 C：接真实知识库与长期记忆

> 适合：智能体要检索真实文档、或需要跨会话记住事实。

### C.1 起 pgvector（PostgreSQL + 向量扩展）

```bash
docker run -d --name agent-platform-pgvector \
  -e POSTGRES_PASSWORD=pgvector_pwd \
  -p 5432:5432 \
  pgvector/pgvector:pg16
```

建表 —— 平台自带迁移脚本，直接用它，别手写：

```bash
# 迁移脚本在 adapter 模块里
docker exec -i agent-platform-pgvector psql -U postgres -d agent_platform \
  < agent-platform-adapter/src/main/resources/db/migration/V2__agent_platform_knowledge.sql
```

脚本建的东西是：

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS agent_platform_knowledge_document (
    source_id     TEXT        NOT NULL,   -- 来源标识：命中必须可溯源
    knowledge_id  TEXT        NOT NULL,   -- 知识库标识：检索的隔离维度
    content       TEXT        NOT NULL,   -- 文档内容
    embedding     vector(1536) NOT NULL,  -- 语义向量
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_agent_platform_knowledge_document PRIMARY KEY (knowledge_id, source_id)
);

-- 知识库索引：检索恒带 knowledge_id = ?，让过滤走索引而非全表扫描
CREATE INDEX IF NOT EXISTS ix_agent_platform_knowledge_document_knowledge
    ON agent_platform_knowledge_document (knowledge_id);

-- 向量索引：HNSW + 余弦距离，与检索 SQL 的 <=> 算子对应
CREATE INDEX IF NOT EXISTS ix_agent_platform_knowledge_document_embedding
    ON agent_platform_knowledge_document USING hnsw (embedding vector_cosine_ops);
```

> **主键是复合的** `(knowledge_id, source_id)` —— 不是自增 ID。
> 同一知识库内来源标识唯一。
>
> **向量维度 1536** 固定 —— 换维度要同步改实现声明的
> `PortCapability.VECTOR_DIMENSION`，否则装配期报「向量维度不匹配」。
>
> 长期记忆表是**另一张**表 —— 它按「作用域」（租户 + 归属主体）隔离，
> 而知识文档表按「知识库」隔离。两张表的隔离维度不同，因此不合并。

### C.2 换掉知识检索与记忆的实现

| 端口 | 生产实现 | 降级实现 |
|---|---|---|
| `knowledge.retriever` | `pgvector` · `chroma` · `http` | `in-memory` · `local-lexical` |
| `memory.semantic` | `pgvector` · `mem0` | `in-memory` |

**换实现由部署配置决定**，写在应用配置的 `agent-platform.ports.*`：

```yaml
agent-platform:
  ports:
    knowledge-retriever:
      implementation: knowledge.retriever.pgvector
      options:
        knowledge.retriever.pgvector:
          jdbc-url: ${VECTOR_JDBC_URL}
          vector-dimension: "1536"
    memory-semantic:
      implementation: memory.semantic.pgvector
      options:
        memory.semantic.pgvector:
          jdbc-url: ${MEMORY_JDBC_URL}
```

**三条要点**：

1. **键名把端口标识的点号换成横线**：`knowledge-retriever` ↔ `knowledge.retriever`。
2. **凭据走环境变量**：上面的 `${VECTOR_JDBC_URL}` 是变量名，值由运行环境注入。
3. **向量维度必须与建表一致**：上面写 `"1536"`，
   而建表脚本里是 `vector(1536)` —— 对不上会在装配期报「向量维度不匹配」。

**配错了不会静默**：

| 配置问题 | 现象 |
|---|---|
| 实现标识不存在 | 启动失败，消息含端口标识与实现标识 |
| 实现缺必需参数 | 启动失败，消息列出缺哪个参数 |
| 实现依赖不可达 | **切到降级实现**，快照标记 `degraded=true` |

**降级能被审计**：装配快照记录每个端口的落点。
「为什么这次装配用的是本地词法检索而不是 pgvector」，看快照就有答案。

### C.3 语义记忆（Mem0）

`Mem0SemanticMemoryAdapter` 通过 HTTP 调用 Mem0 的语义记忆 API，
并把作用域（`tenant_id` / `owner_key`）下推到查询条件 ——
多租户下的记忆不会互相串。

**本节做完了应该看到**：智能体能检索到真实文档；跨会话能记住事实。

---

## 对接方式速查表

### 选哪种对接方式？

| 你的场景 | 用什么 |
|---|---|
| Java / Spring Boot 工程，要用平台能力 | **Starter**（§B.2） |
| 从零做一个新智能体 | **Archetype**（§B.3） |
| 要交付给别人 / 上生产 | **`agent:package` + `agent:deploy`**（§B.5） |
| Python / 其他语言 | 目前只能用 **REST 接口**（§A.3）—— 平台未提供跨语言 SDK |
| 完全自定义装配 | **SDK**：`AgentAssembler` + `AgentRuntime` |

> **一个必须说清的缺口**：平台**目前没有暴露「调用智能体」的 HTTP 端点**。
> §A.3 里的 REST 接口覆盖的是**治理面**（发布、回滚、归档、会话、审计、凭据）——
> 智能体的**执行**入口是 Java API（`AgentRuntime.invoke`）。
>
> 这意味着：
> - **Java 工程** —— 直接用 Starter 注入 `AgentRuntime` 调用（§B.2 第 5 步）。
> - **非 Java 调用方** —— 目前**没有**可用的 HTTP 调用路径。
>   如果你的场景是 Python / 前端直连平台，
>   这是一个**平台侧待补齐项**，请勿假设 REST 接口能调用智能体。
>
> 平台侧已具备的能力：`AgentRuntime` 在 server 里已完整装配
> （含 `AgentInvoker` 的真实实现），缺的只是一个控制器。

### 核心 API 速查

```java
// 装配一个智能体（拿到可运行句柄）
AgentHandle handle = runtime.assemble("order-assistant", "1.0.0");

// 调用
AgentInvoker.InvocationResult result =
        runtime.invoke("order-assistant", "1.0.0", sessionId, input);
// result.success() / result.output()

// 注册能力（生产路径）
DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
AgentAssembler assembler = AgentAssembler.create(registry);
```

### 配置键速查

| 键 | 作用 |
|---|---|
| `agent-platform.deployment-profile` | `default`（4 单元）\| `layer-by-layer`（17 单元） |
| `agent-platform.agent-name` / `agent-version` | 默认智能体名称与版本 |
| `agent.platform.spec-file` | 定义文件路径（Spring 侧） |
| `agent.platform.base-url` | 平台地址（Spring 侧） |
| `agent.platform.token-env` | 平台令牌的环境变量**名**（Spring 侧） |
| `agent.platform.default-tenant` | 默认租户 |
| `agent.platform.default-model` | 默认模型标识 |

> **两套配置，别搞混**：
> - **Spring 侧**（`application.yml` 的 `agent.platform.*`）—— 运行期用，
>   平台以 Starter 嵌进你的工程时生效。
> - **脚手架契约侧**（`agent-platform-config.json`）—— **发布期**用，
>   `agent:deploy` 读它来确定制品仓库地址与平台地址。
>
> 字段是 **camelCase**（`baseUrl` / `tokenEnv` / `serverId`），
> 且**未知字段会报错** —— 写错会明确失败并列出可用字段。

---

## 路线 D：运维执行单元（副作用、恢复、观测、审批）

这一节回答线上最常见的问题：**某个工具调用卡住了 / 结果不知道有没有生效 / 有人要审批**。

### D.1 先判断调用处于什么状态

| 状态 | 含义 | 你该做什么 |
|---|---|---|
| 运行中 | 还在调用 | 未超期就等；超期走恢复扫描 |
| **超时** | 没在期限内返回 | **不要重试** —— 外部动作可能已发生 |
| **未知** | 不知道外部动作有没有发生 | **先查证**，再决定 |
| 成功 / 失败 / 取消 | 已有结论 | 不再动它 |

> **最重要的一条**：超时与未知都**不是失败**。
> 把「没回音」当「没发生」然后重试，就是重复发信、重复扣款的经典成因。

### D.2 处置「结果未知」的调用

系统提供三种查证结论，各自对应唯一安全的动作：

| 查证结论 | 系统动作 | 为什么 |
|---|---|---|
| 确认已发生 | 记为成功，**不再重放** | 重放就是重复副作用 |
| 确认未发生 | 允许新的尝试（幂等键不变） | 安全，可以再试 |
| **无法查证** | **转人工审批** | 没有依据时，猜错的代价不对称 |

`无法查证` 转人工不是偷懒：外部系统没提供查询能力时，任何自动决定都是赌博。

### D.3 看积压与耗时

| 看什么 | 怎么读 |
|---|---|
| 发件箱积压 | `outbox_event` 中待发送条数持续增长 = 投递器没在跑或下游不可用 |
| 未知/超时数 | 单独计数，**不要**并进「错误率」看 |
| 耗时分位 | 中位数看常态，p95 看长尾 |

> 事件投递是**至少一次**：消费方必须按事件标识去重。
> 看到重复事件是设计内的，不是 bug。

### D.4 审批一个高危动作

| 规则 | 说明 |
|---|---|
| 只有有效批准才放行 | 已批准 **且** 未过期 |
| 决定不可逆 | 批准后不能改判拒绝，反之亦然；改主意要重新申请 |
| 过期由当前时刻计算 | 不需要等后台任务；过期后必须重新申请 |
| 同一调用只有一张待审批单 | 两张互相矛盾的审批会让执行方无法判断信谁 |
| 批准不放宽防重 | 同一步骤批准两次，外部工具仍只被调用一次 |

拒绝**必须**说明理由 —— 没有理由的拒绝在审计时等于没有记录。

**经 REST 操作审批**（平台服务形态）：

| 动作 | 请求 |
|---|---|
| 申请 | `POST /api/v1/approvals`，体含 `approvalId`、`toolCallId`、`toolId`、`actionType`、`requestedBy`、`reason` |
| 待审批清单 | `GET /api/v1/approvals?limit=50` |
| 查一张 | `GET /api/v1/approvals/{approvalId}` |
| 批准 | `POST /api/v1/approvals/{approvalId}/approve`，体含 `decidedBy`、`note` |
| 拒绝 | `POST /api/v1/approvals/{approvalId}/reject`，体含 `decidedBy`、`note`（必填） |

风险级别**由平台按工具与动作判定**，不由请求方声明：请求里说「这是只读操作」不会让它变成只读。
认不出来的工具一律按「需审批」处理。

并发下第二个人提交决定会收到 **409**，而不是静默覆盖前者的决定。

### D.4.1 开启恢复扫描

默认**关闭**。开启后平台按固定间隔扫描超期与结果未知的调用，并把发现记入审计中心：

```yaml
agent-platform:
  recovery-scan:
    enabled: true
    interval-seconds: 60   # 扫描间隔
    limit: 100             # 每类最多扫描条数
```

| 事实 | 含义 |
|---|---|
| 首轮立即执行 | 不等一个完整间隔，避免重启后第一分钟成为盲区 |
| 只分流、不重放 | 扫描只回答「哪些调用需要谁来过问」，重放仍由查证结论与人工决定 |
| 默认关闭 | 后台线程是部署方的显式选择，不是引入依赖的副作用 |
| 失败不静默 | 某轮失败的原因可查询，不会让「看起来还在跑、实际每轮都失败」蒙混过去 |


### D.5 之后的排查顺序

1. 看调用状态（D.1）。
2. 未知 → 查证（D.2）。
3. 会话已终结 → 迟到结果只留痕，不改结论；不要试图「复活」它。
4. 需要人工 → 走审批（D.4）。
5. 都正常但还是慢 → 看追踪里最慢的一步（D.3）。

---

## 常见问题

### 启动就报「未知的部署单元 profile」

配置值拼错了。用 `default` 或 `layer-by-layer`。

### 装配报「能力未注册」

用了 `withAdapterBuilder()` 单一路径。
用 `DefaultCapabilityWiring.registerInto` 注册默认能力。

### 装配报「装配未接入端口注册表」

自建装配路径没挂载端口注册表。用 Starter 自动配置，
或手工把 `DefaultPortRegistry` 传给 `DefaultCapabilityRegistry`。

### 装配报「端口实现未注册」

部署配置的实现标识拼错了。对照 §C.2 的实现全表核对标识。

### 装配报「缺少必需参数」

端口实现的依赖参数没配全。按报错列出的参数名补 `options`（见 §C.2）。

### 装配报「向量维度不匹配」

实现声明的维度与定义要求不符。对齐 `PortCapability.VECTOR_DIMENSION`。

### `agent:validate` 报「零工具类通过」

没先 `compile`。先 `mvn clean compile` 再校验。

### 工具运行期永远不被调用

`@AgentTool` 标识与 `agent.yaml` 的 `tools[].id` 对不上。两边改成一致。

### 沙箱装配失败

Docker daemon 与 K8s 集群都不可达。启动 Docker 服务，或检查 kubeconfig。

### `docker compose build` 长时间无输出

在下载基础镜像，不是卡死。
`docker compose build --progress=plain` 看进度；
若卡在 `transferring context` 且数值很大，说明 `.dockerignore` 失效了
—— 正常应在 1 MB 以内。

### 改了 pom 的依赖方向后构建失败

Enforcer 或分层守护拦住了。**这是预期行为** —— 依赖方向是硬约束。

### 编排起不来，报健康检查失败

宿主机端口被占。`docker compose ps` 看状态；换端口映射。

---

## 下一站

| 你想…… | 看这份 |
|---|---|
| 了解 17 层每一层解决什么问题 | [17 层逐层讲解](layers/README.md) |
| 写厂商适配器 / 接自有数据源 | [二次开发指南](secondary-development.md) |
| 知道本期**没做**什么 | [已知限制清单](known-limitations.md) |
| 理解为什么这样分层 | [架构方案 §A.0](agent-platform/AI原生应用17层架构落地方案.md) · [ADR 目录](adr/) |
| 部署到裸机 / K8s | [部署手册](deployment-runbook.md) |
