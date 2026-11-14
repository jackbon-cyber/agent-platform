# agent-platform-config

脚手架配置契约 —— 组织信息、制品坐标、制品仓库地址、平台地址、观测配置与默认能力集合。

## 模块职责与边界

本模块只负责**配置的表示与读取**，不负责任何运行时行为。

- **零框架依赖**：不依赖 `io.agentscope:*`，也不依赖 Spring / 数据库 / 向量库等任何技术栈。
- **不承载凭据**：本模块只承载凭据的**引用**（环境变量名、`settings.xml` 的 serverId），
  绝不承载凭据本身。
- **唯一结构载体**：配置向导页面、Archetype、Maven Plugin **三方共用本模块的同一份结构**。

## 对外暴露的类型清单

| 类型 | 职责 |
|---|---|
| `ScaffoldConfig` | 配置契约根对象（组织信息 / 坐标 / 制品仓库 / 平台 / 观测 / 默认能力集合） |
| `ScaffoldConfigLoader` | 配置读取器：三条路径（文件 / 文本 / 字节）产出**完全相同**的结果 |
| `ScaffoldConfigProjection` | 派生投影 —— Archetype 与 Plugin **共用**的唯一取值入口 |
| `ScaffoldConfigException` | 配置缺失、格式非法或必填项缺位时抛出 |
| `SecretScanner` | 凭据明文扫描器 —— 把「产出文件不含密钥明文」变成可执行的检查 |

## 「三方共用同一结构」

| 方 | 怎么用 | 产出 |
|---|---|---|
| **配置向导页面** | 产出 `agent-platform-config.json` | 这份 JSON 本身 |
| **Archetype** | 经 `ScaffoldConfigLoader` 读取 → `ScaffoldConfigProjection` | 生成模板里的坐标、包名与默认能力集合 |
| **Maven Plugin** | 经 `PluginConfig`（内部复用同一个 `ScaffoldConfigLoader`）→ `ScaffoldConfigProjection` | 打包与发布用的坐标、仓库地址与平台地址 |

三方读**同一份文件**、经**同一个读取器**、经**同一层投影** ⇒ 产出**相同结果**。

这条要求**不是约定，而是被测试证明的事实**：
`ScaffoldConfigContractTest`（maven-plugin 模块）让三方分别读同一份配置并逐项比对派生值；
`ConfigWizardPageContractTest`（本模块）直接读配置向导页面的源码，
把 `buildConfig()` 各段落的字段名与本契约逐字比对 ——
页面改了字段而契约没改（或反之），测试立即失败。

## 缺失即失败

除两个被显式豁免的字段外，其余字段缺失一律抛 `ScaffoldConfigException`：

| 豁免字段 | 缺省值 | 为什么豁免 |
|---|---|---|
| `observability.sampleRatio` | `1.0` | 全采样是安全的缺省，语义明确 |
| `platform.defaultTenant` | `"default"` | 单租户阶段的缺省，语义明确 |

其余字段（坐标、仓库地址、平台地址、观测端点、服务名、能力集合……）缺失即报错，
错误消息**逐项列出缺失的字段路径**。

**为什么不用默认值兜住**：坐标写错、仓库地址写错若被默认值兜住，
会一路带到发布阶段才炸 —— 错误离现场越远越贵。

## 未知字段一律拒绝

Jackson 开启 `FAIL_ON_UNKNOWN_PROPERTIES`：把 `nexus` 写成 `nexsus` 会立即失败并指出字段名。
静默忽略会让用户以为配置生效了。

## 凭据绝不进本结构

本契约只承载两类**引用**：

| 字段 | 形态 | 凭据本体在哪 |
|---|---|---|
| `platform.tokenEnv` | 环境变量名（如 `AGENT_PLATFORM_TOKEN`） | 进程环境 |
| `nexus.serverId` | `settings.xml` 中的 server 标识 | `~/.m2/settings.xml` 的对应 `<server>` |

**自动化守护**（`ScaffoldConfigSecretGuardTest`）：

1. 配置契约**不得暴露任何凭据型访问器**（反射检查，引用型访问器豁免）；
2. 配置向导产出的文件**不含任何明文密钥**（逐键值递归扫描）；
3. `nexus` **只承载 serverId**，不承载用户名或密码；
4. 扫描器本身**能识别真正的明文密钥**（已知凭据形态前缀 / `Bearer` 头 / 小写连字符长串）——
   守护必须是**有效的**，不是恒真断言。

## 依赖约束

| 允许 | 禁止 |
|---|---|
| JDK（`java.*`） | `io.agentscope:*`（含传递引入） |
| Jackson（**仅实现层**，用于配置 JSON 的读写） | 序列化库类型出现在**公开契约签名**里 |

`ScaffoldConfigLoader` 是唯一使用 Jackson 的地方；
`ScaffoldConfig` 及其嵌套 record 的公开签名只出现平台自身的类型。

## 测试

```
mvn -f agent-platform/pom.xml -pl agent-platform-config test
```

覆盖内容包括：字段读取、三条读取路径的等价性、必填项缺失、未知字段、
两个豁免字段的缺省语义、投影层的确定性与逐项一致性、
凭据明文守护（含守护自身的有效性反证）、配置向导页面的结构一致性。
