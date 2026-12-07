# ${artifactId}

${agentDescription}

由 `agent-platform-archetype` 生成的智能体工程。

## 工程结构

| 路径 | 作用 |
|---|---|
| `pom.xml` | 构建描述：依赖智能体平台与打包插件 |
| `src/main/resources/agent.yaml` | **智能体定义文件** —— 能力开关就在这里 |
| `src/main/resources/application.yml` | 应用配置（**不含任何密钥明文**） |
| `src/main/java/${packageName}/tools/AgentTools.java` | 业务工具类骨架 |
| `src/test/java/${packageName}/tools/AgentToolsTest.java` | 工具类单元测试 |

## 常用命令

```bash
# 1) 编译并测试（生成后可直接执行）
mvn clean test

# 2) 校验智能体定义（结构、能力标识、工具签名）
mvn agent:validate

# 3) 打包智能体制品（定义文件 + 工具类产物 + 技能资源 + 描述清单）
mvn agent:package
```

> `agent:package` 的产物位于 `target/agent-package/`。

## 调整能力

**只改 `src/main/resources/agent.yaml` 里的 `capabilities` 列表即可**，
无需改动任何 Java 代码。改完执行 `mvn agent:validate` 校验。

可用的能力标识（契约全表 15 项，标识不可拼写）：

```
memory.shortterm  memory.working   memory.longterm   memory.episodic
memory.mindstate  rag.generic      rag.ontology     sandbox
skills            mcp.client       mcp.server       tracing
permission        multiagent       toolsearch
```

模板预置了其中 8 项**已实现**的能力。声明尚未实现的能力会在装配期得到
可定位的错误 —— 平台不会静默忽略。

## 开箱即用：能力不需要你接线

预置的 8 项能力**开箱可用** —— 平台在装配期会为它们接上默认实现，
不需要你写任何配置或代码：

| 能力 | 默认实现 | 外部依赖 |
|---|---|---|
| `memory.shortterm` / `memory.working` | 进程内缓冲 | 无 |
| `rag.generic` | 本地词形检索 | 无 |
| `skills` | 读取 `src/main/resources/skills` 下的技能目录 | 无（目录不存在时可用技能集为空，不是错误） |
| `mcp.client` | 默认工厂 + 进程内审计 | 无 |
| `tracing` / `permission` | 平台内置 | 无 |
| `sandbox` | **由部署侧探测决定** | 见下 |

### 沙箱后端：部署侧探测，不在定义里

沙箱后端**不在智能体定义里**（定义里只有策略，没有后端标识）。
平台在装配期按可用性探测选择：

1. `docker` **daemon 可达** → 容器化后端；
2. 否则 `kubectl` **集群可达** → 编排集群后端；
3. **两者都不可用** → 装配期失败，并明确指出后端不可用。

> 第 3 条只在定义**声明了** `sandbox` 能力时触发。
> 没声明沙箱的智能体完全不受影响 ——
> 「未声明的能力不产生任何副作用」。

探测执行一条**只读、零副作用**的命令（`docker version` / `kubectl version`），
判定的是「这个后端**真的能用**」，而不只是「可执行文件在 `PATH` 里」。

> 为什么不是只查 `PATH`：Windows 上 Docker Desktop 没启动时，
> `docker.exe` 一直在，但 daemon 连不上 ——
> 只查 `PATH` 会让装配期误判「可用」，把失败推迟到真实业务要建沙箱时。
> 探测有超时（默认 5 秒），超时后进程被强制销毁，不留孤儿进程。

不可用时给出的诊断会**区分两种情况**，因为处置动作完全不同：

| 情况 | 诊断 | 怎么处置 |
|---|---|---|
| 可执行文件不在 `PATH` | 「…可执行文件（未在 PATH 中找到）」 | 安装 CLI |
| 可执行文件在但服务不可达 | 「…daemon 不可达」/「…集群不可达」 | 启动 Docker 服务 / 检查 kubeconfig |

## 本地运行

```bash
# 需要模型凭据（环境变量）
mvn agent:run -Dagent.input="你好"
```

`agent:run` 会读取定义、装配出智能体并驱动它执行一次输入。
框架在**装配期**就解析模型标识，因此需要模型凭据已通过环境变量提供。

## 编写业务工具

在 `AgentTools` 里加方法，并遵守调用契约：

```java
@AgentTool(description = "按订单标识查询订单")
public String queryOrder(
        @Parameter(name = "orderId", type = ParameterTypes.STRING) String orderId) {
    return "...";
}
```

要点：

- 方法必须是 `public` 的**实例**方法；
- **每个参数**都要标 `@Parameter`，并给出参数名与参数类型；
- 参数类型只能是 `string` / `integer` / `number` / `boolean` / `object` / `array`；
- `@AgentTool` 的标识（缺省取方法名）必须与 `agent.yaml` 里 `tools[].id` 对得上 ——
  否则这个工具在运行期永远不会被调用。

`mvn agent:validate` 会逐方法检查以上各点，并指出是哪个工具类、哪个方法出的问题。

## 凭据

本工程**不包含任何密钥明文**。需要凭据时只写环境变量名
（如 `AGENT_PLATFORM_TOKEN`），由运行时的环境提供。
