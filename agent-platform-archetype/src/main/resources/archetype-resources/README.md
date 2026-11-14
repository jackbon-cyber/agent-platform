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

可用的能力标识（契约全表 14 项，标识不可拼写）：

```
memory.shortterm  memory.working   memory.longterm   memory.episodic
rag.generic       rag.ontology     sandbox           skills
mcp.client        mcp.server       tracing           permission
multiagent        toolsearch
```

模板预置了其中 8 项**已实现**的能力。声明尚未实现的能力会在装配期得到
可定位的错误 —— 平台不会静默忽略。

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
