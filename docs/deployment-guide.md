# 部署指南　两种 profile 怎么选、怎么起

> 面向对象：接手这套骨架、准备把它部署到自己环境里的架构师与运维。
>
> **先读这一句**：17 层是**架构分层**（代码结构与依赖方向），
> 部署单元是**打包决策**（几个进程、怎么编排）。
> 两者正交 —— 换 profile **不改变平台行为**，只改变部署形态。
> 依据见 [ADR-0007](adr/ADR-0007-layering-vs-deployment-unit.md)。

---

## 一、先回答一个问题：我该用哪个 profile

| 你的处境 | 选哪个 | 理由 |
|---|---|---|
| 第一次部署，运维团队只有几个人 | `default` | 四个部署单元可以先由**一个进程**承载，链路跑通后再按需拆 |
| 已有 Kubernetes 平台，需要每个服务独立扩缩容 | `default`（四进程） | 四个单元的流量特征差异明显，合并会拖累扩容粒度 |
| 有严格合规要求（每个能力域要独立审计、独立部署） | `layer-by-layer` | 17 层各成一个部署单元，审计边界最细 |
| 想先看看分层长什么样 | `default` | 单进程承载四个单元，但拓扑接口仍能给出 17 层的完整归属 |

**两个 profile 的层集合完全相同** —— 都是 17 层，每层都恰好归属一个部署单元。
所以这不是「功能多少」的选择，是「运维复杂度」的选择。

---

## 二、profile 怎么配

```yaml
agent-platform:
  deployment-profile: ${AGENT_PLATFORM_DEPLOYMENT_PROFILE:default}
```

| 取值 | 部署单元数 | 说明 |
|---|---|---|
| `default` | 4（`gateway` / `agent-runtime` / `platform-support` / `knowledge-memory`） | 默认 |
| `layer-by-layer` | 17（每层一个） | 逐层独立部署 |

**写错会在启动时报错，不会静默回退。**
这是刻意的：静默回退会让平台看起来正常，只是少了几层能力 ——
而这个差异要到业务方用到底层能力时才会被发现。

---

## 三、部署单元怎么分层的

### 默认 profile

| 部署单元 | 覆盖层 | 为什么这么分 |
|---|---|---|
| `gateway` | 1 / 2 / 7 / 9 | 网关类流量特征一致，可独立扩容与高可用 |
| `agent-runtime` | 4 / 5 / 6 | 智能体运行时是流量敏感型，单独扩容 |
| `platform-support` | 12 / 13 / 14 / 15 / 16 / 17 | 支撑类变化频率低，合并降低运维面 |
| `knowledge-memory` | 10 / 11 | 知识与记忆共享存储与索引 |

### 逐层 profile

每层一个部署单元，共 17 个。

**两个例外**：第 3 层（消息队列）与第 8 层（模型）**不独立成进程** ——
它们是外部组件的**客户端**，独立部署只会多出两个只有转发代码的空壳进程。
它们以库的形式嵌入使用它们的单元。

---

## 四、跑起来

### 最小验证（先确认平台能起）

```bash
cd agent-platform
mvn clean install -DskipTests

cd agent-platform-server
java -jar target/agent-platform-server-0.1.0-SNAPSHOT-exec.jar
```

确认健康：

```bash
curl http://localhost:8080/actuator/health
# {"status":"UP", ...}
```

### 确认当前跑的是哪一套

```bash
curl http://localhost:8080/api/v1/deployment/topology
```

返回里包含：

| 字段 | 含义 |
|---|---|
| `profile` | 当前生效的 profile（`DEFAULT` / `LAYER_BY_LAYER`） |
| `coveredLayerCount` | 覆盖的层数（4 的 profile 仍是 17 层） |
| `units` | 部署单元清单，含各自 `deployedLayers` 与 `embeddedLayers` |
| `layerToUnit` | 层号 → 部署单元标识的完整映射（17 层全覆盖） |

**这个接口是运维的「事实来源」** ——
「配了 profile 到底生效没有」不需要翻配置文件和重启日志。

### 换 profile

```bash
java -jar agent-platform-server-0.1.0-SNAPSHOT-exec.jar \
  --agent-platform.deployment-profile=layer-by-layer
```

或用环境变量：

```bash
export AGENT_PLATFORM_DEPLOYMENT_PROFILE=layer-by-layer
```

---

## 五、多进程怎么编排

平台的 `DeploymentManifest` 描述了「**哪个进程承载哪个部署单元**」：

```java
// 默认 profile：四个单元先由一个进程承载 —— 第一次部署最省事
DeploymentManifest.defaultSingleProcess();

// 默认 profile：四个单元各一个进程 —— 按流量特征分别扩容
DeploymentManifest.defaultFourProcesses();

// 逐层 profile：每层一个进程
DeploymentManifest.layerByLayerProcesses();
```

`DeploymentUnitProjection` 是这两者之下的<b>层归属模型</b> ——
它把 17 层投影到部署单元上，并在<b>构造期</b>守住「每一层恰好归属一个部署单元」
这条不变式。漏掉的层意味着该层的能力无处安放；
重复归属意味着分层退化成了包名约定。

**编排清单本身不在平台里** —— 因为它是**部署形态**层面的产物，
取决于你用 compose 还是 k8s、用什么监控体系。
平台交付的是**模型**，你按自己的体系把模型实例化即可。

一个刻意的约束：`DeploymentManifest` 在构造期就拒绝
「有部署单元没有任何进程承载」的情况 ——
没人承载的单元意味着「这一层在本次部署里不存在」，
而平台照样能启动、接口照样能通，只在业务方用到底层能力时才暴露。

---

## 六、依赖方向不会随 profile 变

不管用哪个 profile，**代码结构的依赖方向是同一套**，
由构建期强制：

| 等级 | 模块 | 允许依赖 |
|---|---|---|
| L0 | `spi` / `spec` | 契约层之间（无框架依赖、无厂商 SDK） |
| L1 | `core` | L0 + L2（框架实现出口） |
| L2 | `adapter` | L0（**唯一**允许直接引用厂商 SDK 的层） |
| L3 | `runtime` / `server` / `starter` / `config` | L1 + L2 + L4 |
| L4 | `bi` / `e2e` | L3 |

**双重强制**：

- Maven Enforcer 拦「某坐标在本模块里不许出现」（如 harness 只许在 adapter）
- `LayerDependencyGuard` + `LayerDependencyGuardRealGraphTest` 直接解析**真实的 `pom.xml`**，
  拦「某模块依赖了它不该依赖的层」与「依赖成环」

后者必须读真实 pom —— 一份独立维护的依赖清单很快就会与现实漂移，
漂移之后这道守护守护的是一个已经不存在的图形。

---

## 七、新增实现必须通过契约测试才能被装配

契约测试的价值在于「同一端口的多个实现通过同一组断言」。
但这个保证有前提 —— **所有实现都真的跑了那组断言**。

新增一个实现时，最容易发生的事是：实现写完了、编译过了、单测也过了，
但**没人把它加进契约测试的参数清单**。
后果是：新实现的行为与其它实现不一致，而没有任何测试会失败。

平台对此有**装配期门禁**：

```java
PortContractGate gate = new PortContractGate();
DefaultPortRegistry registry = new DefaultPortRegistry(gate);

// 契约测试跑完后登记「我验证了哪些实现」
gate.markVerified("message.bus", "message.bus.kafka");

// 装配期：未通过契约测试的实现不得进入装配
PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);
```

门禁只管「**这次要用的**实现是否可信」——
注册表里为将来准备的备用适配器不会阻塞当前发布。

---

## 八、常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 启动报「未知的部署单元 profile」 | 配置值拼错了 | 用 `default` 或 `layer-by-layer` |
| 拓扑接口的 `layerToUnit` 少了某层 | profile 装配异常 | 查启动日志；层归属不变式在构造期就会失败 |
| 装配报「以下实现未通过契约测试」 | 新增实现没进契约测试清单 | 把实现加进对应端口的契约测试参数清单 |
| 装配报「向量维度不匹配」 | 实现声明的维度与定义要求不符 | 对齐 `PortCapability.VECTOR_DIMENSION` |
| 改了 pom 的依赖方向后构建失败 | Enforcer 或分层守护拦住了 | 这是预期行为 —— 依赖方向是硬约束 |

---

## 相关文档

- [部署手册（手把手）](deployment-runbook.md) —— 从零把平台跑起来的完整过程
- [接入手册](onboarding-guide.md) —— 怎么在工程里用上 17 层能力
- [架构方案 §A.0 分层 ≠ 部署单元](agent-platform/AI原生应用17层架构落地方案.md)
- [ADR-0007 分层实现与部署单元是两个独立维度](adr/ADR-0007-layering-vs-deployment-unit.md)
- [已知限制清单](known-limitations.md)
- [二次开发指南](secondary-development.md)
