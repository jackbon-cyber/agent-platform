# agent-platform-archetype

智能体工程骨架模板 —— 生成含构建描述、定义文件、工具类骨架、应用配置与说明文件的工程。

## 模块职责与边界

本模块产出一个**可被 `mvn archetype:generate` 使用的工程模板**。

- **零框架依赖**：不依赖 `io.agentscope:*`。
- **不包含业务逻辑**：模板里只有骨架 —— 工具方法是示例，业务方替换成自己的。

## 生成结果包含什么

| 路径 | 内容 |
|---|---|
| `pom.xml` | 构建描述：依赖智能体平台与打包插件 |
| `README.md` | 说明文件：命令序列、能力开关说明、工具方法契约、凭据约定 |
| `src/main/resources/agent.yaml` | **智能体定义文件** —— 能力开关就在这里 |
| `src/main/resources/application.yml` | 应用配置（**不含任何密钥明文**） |
| `src/main/java/<packageName>/tools/AgentTools.java` | 业务工具类骨架 |
| `src/test/java/<packageName>/tools/AgentToolsTest.java` | 工具类单元测试 |

`packageName` 是**父包**（如 `com.example.demo`），工具类落在它的 `tools` 子包下。

## 生成结果可直接构建

这是 8.1 的 SHALL 条款，由 `ArchetypeGeneratedProjectTest` **自动化**证明：
真的生成一个工程，真的在里面跑一次 `mvn clean test`，真的断言编译与测试都通过。

**为什么必须真的跑 Maven，不能只断言文件存在**：
「文件都在」不等于「能构建」。模板里一个拼错的占位符、一个缺失的依赖、
一段编译不过的骨架代码，都只有真跑一次构建才会暴露。
前几批反复被打回的原因之一，正是「文档声称能跑、实际跑不通」。

## 能力开关

**只改 `src/main/resources/agent.yaml` 里的 `capabilities` 列表即可**，
无需改动任何 Java 代码。改完执行 `mvn agent:validate` 校验。

模板预置了 8 项**已实现**的能力：

```
memory.shortterm  memory.working  rag.generic  sandbox
skills            mcp.client      tracing      permission
```

预置的**全部**是已实现的能力 —— 照抄即可得到一份能装配、能打包的定义。
声明尚未实现的能力（如 `rag.ontology`）会在装配期得到**可定位的错误** ——
平台不静默忽略。

可用的能力标识全表是 14 项，见 `agent-platform-spec` 的 README。

## 工具类的调用契约

骨架里的工具方法示范了平台对业务工具的全部要求：

```java
@AgentTool(description = "按订单标识查询订单")
public String queryOrder(
        @Parameter(name = "orderId", type = ParameterTypes.STRING,
                description = "订单标识") String orderId,
        @Parameter(name = "verbose", type = ParameterTypes.BOOLEAN,
                description = "是否返回详情字段", required = false) boolean verbose) {
    ...
}
```

- 方法必须是 `public` 的**实例**方法；
- **每个参数**都要标 `@Parameter`，并给出参数名与参数类型；
- 参数类型只能是 `string` / `integer` / `number` / `boolean` / `object` / `array`；
- `@AgentTool` 的标识（缺省取方法名）必须与 `agent.yaml` 里 `tools[].id` 对得上 ——
  否则这个工具在运行期永远不会被调用。

`mvn agent:validate` 会逐方法检查以上各点，并指出是哪个工具类、哪个方法出的问题。

## 使用方式

```bash
mvn archetype:generate \
  -DarchetypeGroupId=io.github.itaudio.agentplatform \
  -DarchetypeArtifactId=agent-platform-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DgroupId=com.example.demo \
  -DartifactId=demo-agent \
  -Dversion=1.0.0-SNAPSHOT \
  -DpackageName=com.example.demo.agent \
  -DagentId=demo-agent \
  -DagentDescription="演示智能体" \
  -DdefaultModel=qwen3-max
```

### 模板变量的几个坑（都已踩过并规避）

| 坑 | 现象 | 本模板的做法 |
|---|---|---|
| **变量语法** | `@artifactId@` 不被替换（那是 resources 插件的语法） | 用 archetype 的 `${artifactId}` 语法 |
| **fileSet 的 directory** | 写成 jar 内路径前缀时文件匹配不上 | 写成 **jar 内的精确路径**；根级文件用空 directory |
| **Maven 属性与模板变量冲突** | `${maven.compiler.release}` 被当 archetype 变量替换掉 | 模板里**不使用** Maven 属性占位符，需要的地方写字面值 |
| **Spring 占位符与模板变量冲突** | `${ENV:default}` 让生成时报 Velocity 解析错误 | `application.yml` 只写字面值，环境变量**名字**写在注释里 |
| **包名默认带连字符** | `${groupId}.${artifactId}` 里 artifactId 常是 `demo-agent` → 非法包名 → 编译失败 | 默认值用 `${groupId}.agent` |
| **包声明与目录对不上** | archetype 的 packaged 语义是「替换 packageName 的**最后一段**」 | `packageName` 是**父包**，工具类落在 `${packageName}.tools` |

### 包名与落点的对应关系

| 参数 | 值 | 工具类落点 | 包声明 |
|---|---|---|---|
| `-DpackageName=com.example.demo` | 父包 | `src/main/java/com/example/demo/tools/AgentTools.java` | `package com.example.demo.tools;` |

`ArchetypeGeneratedProjectTest#theGeneratedPackageDeclarationMatchesItsDirectory`
逐字断言目录路径与包声明一致 —— 二者不一致时生成的工程**必然编译失败**，
而这正是模板最容易出错、也最难一眼看出的地方。

## 凭据

生成的工程**不含任何密钥明文**：
需要凭据时只写环境变量名（如 `AGENT_PLATFORM_TOKEN`），由运行时的环境提供。
`ArchetypeGeneratedProjectTest#theGeneratedProjectCarriesNoPlaintextSecret` 扫描全部产出文件守护这条。

## 测试

```
mvn -f agent-platform/pom.xml -pl agent-platform-archetype test
```

覆盖内容包括：模板资源的结构（五个必备产物齐备）、描述符声明与默认值、
能力开关预置、工具类骨架的调用契约、构建描述模板的依赖接线、
变量语法（`${...}` 而非 `@...@`）、凭据明文守护，
以及**端到端**的「生成 → `mvn clean test` → 断言通过」。
