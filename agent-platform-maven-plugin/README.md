# agent-platform-maven-plugin

智能体脚手架的 Maven 插件 —— `agent:validate` / `agent:package` / `agent:deploy` / `agent:run`。

## 模块职责与边界

本模块提供**构建期**能力：校验智能体定义、产出智能体制品包。
它**不参与运行时装配** —— 装配属于 `agent-platform-core`。

- **零框架依赖**：不依赖 `io.agentscope:*`。
- **Maven API 仅为 `provided`**：`maven-plugin-api` / `maven-core` 由 Maven 运行时注入，
  不打进插件制品。
- **校验内核不依赖 Maven**：校验逻辑抽到 `AgentDefinitionValidator`，
  于是三类非法输入都能用纯单元测试覆盖；Mojo 只负责把结论翻译成构建失败。

## Goals

| Goal | 本期状态 | 行为 |
|---|---|---|
| `agent:validate` | **已实现** | 校验三类内容，任一类非法即**终止构建**并给出可定位错误 |
| `agent:package` | **已实现** | 产出制品包（定义文件 + 工具类产物 + 技能资源 + 描述清单） |
| `agent:deploy` | **P3 推迟至后续变更** | 已登记但**尚未实现** —— 调用必然失败且消息可定位 |
| `agent:run` | **已实现** | 在 Maven 进程内装配并驱动智能体执行一次输入，把响应输出到控制台 |

### 「登记 ≠ 已实现」范式

`agent:deploy` **已被登记**（`mvn agent:deploy` 不会报「未知 goal」），
但**尚未实现**。因此它：

- **必须失败**，绝不静默成功 —— 静默成功会让开发者以为已发布，
  实际什么都没发生，直到下游引用不到制品时才暴露；
- 错误消息**可定位**：指明「本期尚未实现（P3 推迟至后续变更）」、
  当前制品包位置、以及本期可用的替代路径；
- **不在任何外部系统留下半成品条目** —— 本 goal 在任何阶段都不写任何外部状态。

## `agent:run` —— 本地运行

```powershell
mvn agent:run -Dagent.input="你好"
```

**它做什么**：读取工程内的智能体定义（默认 `src/main/resources/agent.yaml`）→
装配出可运行的智能体 → 驱动它执行一次输入 → 把响应输出到控制台。

**「运行成功」的唯一含义**：智能体**被真正驱动并产出了响应**。
装配失败、模型不可达、调用失败 —— 一律以失败结束，
绝不出现「什么都没跑却报告成功」的情况。

| 参数 | 默认值 | 说明 |
|---|---|---|
| `agent.specFile` | `src/main/resources/agent.yaml` | 智能体定义文件路径 |
| `agent.input` | 无 | 本次运行的输入文本 |
| `agent.sessionId` | `agent-run-local` | 会话标识 |
| `agent.timeoutSeconds` | `60` | 调用超时秒数 |

**失败分层可定位**：读取定义 / 定义解析 / 装配 / 调用 —— 四个阶段各自的失败原因可区分，
失败消息含可定位信息但**不含异常堆栈**，也**不含任何凭据**。

### 需要模型可达

框架在**装配期**就解析模型标识，而真实模型需要 API Key 与网络 ——
因此本地运行需要你提供模型凭据（**环境变量**）。

这是真实依赖，本 goal **不注册替身模型** —— 对着假模型跑通是调试一个假象，
不是调试真实智能体。主规格说的是「无需依赖完整的平台服务栈」，没说「无需模型」：
模型服务不是「平台服务栈」。

若装配期报「模型未解析」，检查两件事：
定义里 `model.model` 是否正确、模型凭据的环境变量是否已提供。


## `agent:validate` —— 三类非法输入

| 类别 | 判定依据 | 错误形态 |
|---|---|---|
| **结构非法** | `AgentSpecParser.parseStrict`（**复用**，不另写一套规则） | 字段路径 + 行号 + 列号 |
| **能力标识不可识别** | `CapabilityConfigSchema.CAPABILITY_IDS`（契约全表 14 项） | 字段路径 + 非法标识 + **允许取值集合** |
| **工具方法签名与参数定义非法** | `AgentToolSignatureValidator` | **工具类全名 + 方法名 + 参数序号** + 原因 |

**为什么复用 `AgentSpecParser.parseStrict`**：
它返回**全部**违规项，且 YAML 入口与 JSON 入口共用同一套规则。
若插件自己写一套规则，就会出现「YAML 放行、插件拒绝」的分叉。
`AgentDefinitionValidatorTest#theValidatorSharesTheYamlParserRules` 用测试守住这一点。

**为什么能力标识检查独立于解析结果**：
即使定义因别的原因解析失败，能力标识的问题也必须一并报出 ——
否则用户要修好几轮才能看到全部问题。

### 工具方法的调用契约

工具方法要成为可调用的工具，必须满足：

1. 标注 `@AgentTool`；
2. 方法为 `public` 的**实例**方法（不能是 `static`，不能是 `abstract`）；
3. **每个参数**都标注 `@Parameter`，并给出参数名与参数类型；
4. 参数类型落在 `ParameterTypes` 的允许集合内
   （`string` / `integer` / `number` / `boolean` / `object` / `array`）；
5. `@Parameter.name()` 在方法内唯一 —— 模型按参数名传参，重名会产生歧义；
6. `@Parameter.type()` 与 Java 形参类型**语义相符**（声明 `string` 却用 `int` 形参 → 非法）；
7. 工具标识在类内唯一。

**为什么用注解而不是命名约定**：
「工具方法签名满足调用契约」是 SHALL 条款，必须能被**自动化**判定。
约定式无法给出「哪个工具类、哪个方法」的错误；注解式则可以逐方法检查并精确报错。

## `agent:package` —— 制品包

产出内容：

| 包内路径 | 内容 |
|---|---|
| `agent.yaml` | 智能体定义文件 |
| `lib/` | 业务工具类的编译产物 |
| `skills/` | 技能资源 |
| `manifest.json` | 描述清单 |

描述清单（`manifest.json`）记录：

| 字段 | 内容 |
|---|---|
| `coordinates` | 制品坐标（groupId / artifactId / version / packaging） |
| `capabilities` | 能力集合（**顺序稳定** —— 来自定义文件的声明顺序） |
| `agentscopeVersion` | 运行时框架版本 |
| `dependencies` | 依赖的其它智能体制品（`type=zip`） |
| `integrations` | 集成声明 |
| `checksum` | **内容校验值** |

**内容校验值**是包内各文件内容的 SHA-256 汇总（按相对路径排序后逐个计算再汇总）——
内容变了校验值就变，于是「包被改过」可被检出。
排序保证结果与文件系统遍历顺序无关：**同一份内容在不同机器上得到同一个校验值**。

**校验值排除描述清单自身** —— 这是让校验值**可复算**的唯一做法：
清单里写着校验值，若校验值把清单自身也算进去，
那么「写入校验值」这一步本身就改变了被校验的内容，
事后复算得到的值必然与清单里记的不一样。
排除清单自身后，任何人拿同一个包复算都能得到清单里记的那个值
（`AgentPackageAssemblerTest#theRecordedChecksumIsReproducibleFromTheFinalPackage` 守护这条）。

**打包前必先校验**：调用 `agent:validate` 的同一套内核 ——
定义非法时**不产出任何制品**，构建失败。

**失败路径无残留**：组装在**临时目录**完成，成功后才整体移动到目标目录；
失败时临时目录被删除，目标目录**不会**留下半成品。

## 制品包可被引用

制品包以 `zip` 类型产出（`agent-package.zip`），挂成工程构件，
可被其它工程以 `<dependency>` 引用：

```xml
<dependency>
  <groupId>com.example.demo</groupId>
  <artifactId>demo-agent</artifactId>
  <version>1.0.0-SNAPSHOT</version>
  <type>zip</type>
</dependency>
```

**为什么是 zip 而不是 jar**：智能体制品包是一个**目录**
（定义文件 + 类产物 + 技能资源 + 描述清单），不是一个 jar。
而 Maven 的 `install` 只能安装**文件** ——
所以打包时把包目录压成 zip 挂上去，引用方解包后得到的就是那四样内容。

压缩包的**时间戳固定**，因此同样的内容压出**逐字节相同**的包（可复现、可比对）。

这整条链路（产出 → 安装 → 引用方解析 → 取得工具类与定义）由
`AgentPackageDependencyResolutionTest` **自动化**证明：
真的起两个 Maven 进程，真的装进本地仓库，真的用 `<dependency>` 解析。

## 凭据

凭据**不进入制品包**：

- 插件只从 `~/.m2/settings.xml` 的 server 配置与**环境变量**读取凭据；
- 制品包内容由 `agent:package` 产出，其中**不含**任何凭据 ——
  由 `AgentManifestTest#serializedManifestCarriesNoCredentialField` 守护。

## 配置定位

`PluginConfig` 按以下顺序查找 `agent-platform-config.json`：

1. 从工程 pom 所在目录**向上**逐级查找；
2. 环境变量 `AGENT_PLATFORM_CONFIG` 指向的路径；
3. 用户主目录 `~/.m2/agent-platform-config.json`。

三处都找不到时抛**明确错误**并列出已查找的位置 ——
「找不到配置」必须可诊断，不能默默用默认值。

## 依赖约束

| 允许 | 禁止 |
|---|---|
| JDK（`java.*`）、Maven API（`provided`） | `io.agentscope:*`（含传递引入） |
| `agent-platform-spec`、`agent-platform-config` | 在公开契约签名里出现框架类型 |

## 测试

```
mvn -f agent-platform/pom.xml -pl agent-platform-maven-plugin test
```

覆盖内容包括：三类非法输入的终止与可定位错误、校验内核与 YAML 解析入口的规则一致、
工具签名的各类违规、描述清单的字段完整性与序列化稳定性、内容校验值随内容变化、
失败路径无残留、配置定位的三级查找、配置契约的三方共用一致性。
