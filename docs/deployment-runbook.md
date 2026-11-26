# 部署手册 —— 从零把平台跑起来

> 面向对象：接手这套平台、准备部署到自己环境里的架构师与运维。
>
> **本手册只讲「怎么部署」**。开发接入看 [接入手册](onboarding-guide.md)；
> 17 层每一层解决什么问题，看 [17 层逐层讲解](layers/README.md)；
> 写厂商适配器看 [二次开发指南](secondary-development.md)。
>
> **第一次接触这套平台** —— 先看 [操作手册](operations-manual.md)，
> 它把「部署 + 接入自己的 AI Agent」串成一条完整路径。

---

## 零、动手前先分清两个维度

| 维度 | 是什么 | 改它影响什么 |
|---|---|---|
| **17 层** | **架构分层** —— 代码结构与依赖方向 | 改代码时的归属位置 |
| **部署单元** | **打包决策** —— 几个进程、怎么编排 | 运维复杂度与扩容粒度 |

两者**正交** —— 换部署 profile **不改变平台行为**，只改变部署形态。
依据见 [ADR-0007](adr/ADR-0007-layering-vs-deployment-unit.md)。

---

## 一、选一个 profile

| 你的处境 | 选哪个 | 理由 |
|---|---|---|
| 第一次部署，运维团队只有几个人 | `default` | 四个部署单元可以先由**一个进程**承载，链路跑通后再按需拆 |
| 已有 K8s 平台，需要各服务独立扩缩容 | `default`（四进程） | 四个单元流量特征差异明显，合并会拖累扩容粒度 |
| 有严格合规要求（每个能力域独立审计、独立部署） | `layer-by-layer` | 17 层各成一个部署单元，审计边界最细 |
| 想先看看分层长什么样 | `default` | 单进程承载四个单元，但拓扑接口仍给出 17 层完整归属 |

**两个 profile 的层集合完全相同** —— 都是 17 层，每层恰好归属一个部署单元。
这不是「功能多少」的选择，是「运维复杂度」的选择。

| 取值 | 部署单元数 | 说明 |
|---|---|---|
| `default` | 4（`gateway` / `agent-runtime` / `platform-support` / `knowledge-memory`） | 默认 |
| `layer-by-layer` | 17（每层一个） | 逐层独立部署 |

```yaml
agent-platform:
  deployment-profile: ${AGENT_PLATFORM_DEPLOYMENT_PROFILE:default}
```

> **写错会在启动时报错，不会静默回退。**
> 这是刻意的 —— 静默回退会让平台看起来正常，只是少了几层能力，
> 而这个差异要到业务方用到底层能力时才会被发现。

### 单元怎么分层

**默认 profile：**

| 部署单元 | 覆盖层 | 为什么这么分 |
|---|---|---|
| `gateway` | 1 / 2 / 7 / 9 | 网关类流量特征一致，可独立扩容与高可用 |
| `agent-runtime` | 4 / 5 / 6 | 智能体运行时是流量敏感型，单独扩容 |
| `platform-support` | 12 / 13 / 14 / 15 / 16 / 17 | 支撑类变化频率低，合并降低运维面 |
| `knowledge-memory` | 10 / 11 | 知识与记忆共享存储与索引 |

**逐层 profile：** 每层一个，共 17 个。

> **两个例外**：第 3 层（消息队列）与第 8 层（模型）**不独立成进程** ——
> 它们是外部组件的**客户端**，独立部署只会多出两个只有转发代码的空壳进程。
> 它们以库的形式嵌入使用它们的单元。

---

## 二、路线 A：Docker Compose 一键起（推荐首次）

### 前置条件

- Docker 24+ 与 Docker Compose v2
- 至少 4 GB 可用内存
- 端口未被占用：`8080`（平台）、`8081`（BI 示范应用）、`5432`、`6379`、`5672`、`15672`

### 一条命令

```bash
cd agent-platform/agent-platform-bi/docker
docker compose up -d
```

> **首次构建耗时提示**：会先拉取 `maven:3.9-eclipse-temurin-21` 与
> `eclipse-temurin:21-jre-jammy` 两个基础镜像。若你的网络较慢或走企业代理，
> 这一步可能需要数十分钟 —— 它在下载镜像，不是在编译。
> 镜像到手后，构建本身很快：构建上下文约 6 MB（`agent-platform/.dockerignore`
> 已排除编译产物与无关文件），传输耗时可忽略。
> 想先确认上下文没问题，可执行 `docker compose build --progress=plain`，
> 看 `transferring context` 那一行 —— 它应当在 1 MB 以内。
>
> **构建上下文说明**：编排文件的 `context: ../..` 指向 `agent-platform/` 目录本身，
> 与两个 Dockerfile 里的 `COPY pom.xml ./pom.xml` 相对应 ——
> 编排文件位于 `agent-platform/agent-platform-bi/docker/`，往上一级是 BI 模块目录
> （那里没有 `agent-platform-server/pom.xml`），再往上一级才是仓库根。
> `.dockerignore` 也在仓库根这一层，因此排除清单随仓库版本化。
>
> 可用 `docker compose config` 确认解析结果 —— `context` 应显示 `agent-platform` 的绝对路径。

编排文件 `docker-compose.yml` 用 `depends_on: condition: service_healthy` 把启动顺序写死：

```
postgres(pgvector) → redis → rabbitmq → platform → bi
```

**不靠 `sleep` 猜时间** —— 靠 sleep 会在慢机器上随机失败，而「随机失败」比「明确报错」更伤信任。

### 起了什么

| 服务 | 镜像 | 端口 | 作用 |
|---|---|---|---|
| `postgres` | `pgvector/pgvector:pg16` | 5432 | 第 10/11 层默认存储（带向量扩展） |
| `redis` | `redis:7-alpine` | 6379 | 短期记忆、会话状态、限流计数 |
| `rabbitmq` | `rabbitmq:3-management-alpine` | 5672 / 15672 | 第 3 层消息队列（管理台 15672） |
| `platform` | 本地构建 | 8080 | 平台服务，装配 17 层能力 |
| `bi` | 本地构建 | 8081 | BI 示范应用（智能问数） |

> **组件选择是演示环境的取舍，不是平台的技术绑定。**
> 第 3/10/11 层都是端口化的 —— 换 Kafka、Pulsar、Milvus、达梦都不需要改业务代码，
> 只需换一个 adapter 实现（见 [二次开发指南](secondary-development.md)）。
>
> 演示选 RabbitMQ 只因为它镜像小、启动快、无需额外中间件。

### 验证

**最省事的做法 —— 跑健康检查脚本**：

```powershell
cd agent-platform/agent-platform-bi
pwsh -File scripts/health-check.ps1
```

它逐项检查 6 类问题并给出可定位的失败原因：容器状态、PostgreSQL 就绪、
RabbitMQ 诊断、**演示数据与口径一致性**、服务健康端点。

> 为什么要有这个独立脚本：`docker compose` 的 healthcheck 只回答「容器活着吗」，
> 不回答「整条取数链路能不能用」。演示失败时最耗时的往往不是定位故障，
> 而是判断「到底哪一环没起来」。
>
> 它还会核对「2026Q1 华东区销售额 = 38800000」这类**具体数值** ——
> 数值对不上，说明演示数据与语义层口径打架了。

手工逐项验证：

```bash
# ① 平台健康
curl http://localhost:8080/actuator/health
# {"status":"UP", ...}

# ② 确认当前跑的是哪一套（运维的「事实来源」）
curl http://localhost:8080/api/v1/deployment/topology
```

拓扑接口返回：

| 字段 | 含义 |
|---|---|
| `profile` | 当前生效的 profile（`DEFAULT` / `LAYER_BY_LAYER`） |
| `coveredLayerCount` | 覆盖的层数（4 单元的 profile 仍是 17 层） |
| `units` | 部署单元清单，含各自 `deployedLayers` 与 `embeddedLayers` |
| `layerToUnit` | 层号 → 部署单元标识的完整映射（17 层全覆盖） |

> 「配了 profile 到底生效没有」不需要翻配置文件和重启日志 —— 一次调用就有答案。

```bash
# ③ BI 示范应用健康（返回里含口径版本，同时验证了「本体加载成功」）
curl http://localhost:8081/api/bi/health
# {"status":"UP","caliberVersion":"..."}

# ④ 看有哪些指标与维度可用
curl http://localhost:8081/api/bi/catalog
```

```bash
# ⑤ 发起一次带溯源的取数
curl -X POST http://localhost:8081/api/bi/query \
  -H "Content-Type: application/json" \
  -d '{
    "metricId": "total_sales_amount",
    "dimensions": ["region"],
    "slots": { "region": "华东区" }
  }'
```

响应形如：

```json
{
  "sql": "SELECT ... FROM sales_order WHERE ...",
  "metrics": ["total_sales_amount"],
  "dimensions": ["region"],
  "tables": ["sales_order"],
  "caliberVersion": "...",
  "confidence": 0.92,
  "lowConfidence": false,
  "suggestion": null
}
```

**响应里带上溯源是有意的** —— 一个没有溯源的数字是不可验证的。
用户看到「3830 万元」时，必须同时能看到：用了哪个指标、按哪个口径算的、取自哪张表、哪一版口径定义。

### 演示数据

初始化脚本在 `docker/init/` 下：

| 文件 | 作用 |
|---|---|
| `01-schema.sql` | 建表 + 建只读账号 `bi_reader` |
| `02-demo-data.sql` | 灌入演示数据 |

**只读账号是刻意的** —— 「可执行 SQL 走只读账号」这条约束只有在真的用只读账号时才是真的。
`bi` 容器用的就是 `bi_reader`，不是 postgres 超级用户。

**重置演示数据**：

```powershell
cd agent-platform/agent-platform-bi
pwsh -File scripts/reset-demo-data.ps1
```

或直接重置数据卷：

```bash
cd agent-platform/agent-platform-bi/docker
docker compose down -v          # ⚠️ 删卷，数据回到初始状态
docker compose up -d
```

> `docker compose down -v` 会**删除数据卷**。演示数据可重复灌，但你自己写进库的数据会没。

### 停掉

```bash
docker compose down        # 停止，保留数据
docker compose down -v     # 停止并删除数据卷
```

---

## 三、路线 B：裸机 / K8s 部署

### 3.1 构建产物

```bash
cd agent-platform
mvn clean install -DskipTests
```

产出可执行 jar：

```
agent-platform/agent-platform-server/target/agent-platform-server-0.1.0-SNAPSHOT-exec.jar
```

### 3.2 最小验证（先确认平台能起）

```bash
java -jar agent-platform-server/target/agent-platform-server-0.1.0-SNAPSHOT-exec.jar
```

```bash
curl http://localhost:8080/actuator/health
# {"status":"UP", ...}
```

### 3.3 换 profile

```bash
java -jar agent-platform-server-0.1.0-SNAPSHOT-exec.jar \
  --agent-platform.deployment-profile=layer-by-layer
```

或用环境变量：

```bash
export AGENT_PLATFORM_DEPLOYMENT_PROFILE=layer-by-layer
```

### 3.4 多进程怎么编排

平台的 `DeploymentManifest` 描述了「**哪个进程承载哪个部署单元**」：

```java
// 默认 profile：四个单元先由一个进程承载 —— 第一次部署最省事
DeploymentManifest.defaultSingleProcess();

// 默认 profile：四个单元各一个进程 —— 按流量特征分别扩容
DeploymentManifest.defaultFourProcesses();

// 逐层 profile：每层一个进程
DeploymentManifest.layerByLayerProcesses();
```

`DeploymentUnitProjection` 是这两者之下的**层归属模型** ——
它把 17 层投影到部署单元上，并在**构造期**守住「每一层恰好归属一个部署单元」这条不变式。
漏掉的层意味着该层的能力无处安放；重复归属意味着分层退化成了包名约定。

> **编排清单本身不在平台里** —— 因为它是**部署形态**层面的产物，
> 取决于你用 compose 还是 k8s、用什么监控体系。
> 平台交付的是**模型**，你按自己的体系把模型实例化即可。
>
> 一个刻意的约束：`DeploymentManifest` 在构造期就拒绝
> 「有部署单元没有任何进程承载」的情况 ——
> 没人承载的单元意味着「这一层在本次部署里不存在」，
> 而平台照样能启动、接口照样能通，只在业务方用到底层能力时才暴露。

### 3.5 平台提供的管理接口

| 接口 | 用途 |
|---|---|
| `GET /api/v1/deployment/topology` | 当前生效的部署拓扑与层归属 |
| `GET /api/v1/agents/{name}/current` | 智能体当前生效版本 |
| `GET /api/v1/agents/{name}/versions` | 智能体版本列表 |
| `GET /api/v1/agents/visible?subject=...` | 某主体可见的智能体 |
| `GET /api/v1/sessions/{id}` | 会话详情 |
| `GET /api/v1/sessions/{id}/events` | 会话事件流 |
| `GET /api/v1/audit?actor=&target=&action=&from=&to=` | 审计事件检索 |
| `GET /api/v1/credentials` · `POST /api/v1/credentials` | 凭据元信息与登记 |
| `GET /actuator/health` | 健康检查 |

> 凭据登记接口接收明文，但服务端**立即加密存储** —— 明文不落库、不进日志、不进审计。

---

## 四、生产部署必须知道的六件事

### 4.1 凭据不进配置文件

平台、工程、编排文件里**只写环境变量名**，值由运行环境注入：

```yaml
agent:
  platform:
    token-env: AGENT_PLATFORM_TOKEN      # ← 变量名，不是 token 值
```

编排里：

```yaml
environment:
  AGENT_PLATFORM_TOKEN: ${AGENT_PLATFORM_TOKEN}   # ← 从宿主机环境取
```

> 配置向导产出的 `agent-platform-config.json` 与编排文件在生成时会跑
> **凭据明文扫描**（`SecretScanner`），发现明文密钥直接拒绝产出。

### 4.2 演示用的明文口令必须换掉

compose 文件里 `BI_ALLOW_PLAINTEXT_SECRETS: "true"` **只适用于演示**。
生产必须走密钥管理，并且要接第 15 层（AI 安全体系）的扫描。

### 4.3 沙箱后端要真的可用

声明了 `sandbox` 能力的智能体，装配期会探测后端：
`docker` daemon 可达 → 容器化；否则 `kubectl` 集群可达 → 编排集群；**两者都不可用 → 装配失败**。

生产用 K8s 时，确保 `kubectl` 在平台进程的 `PATH` 里且 kubeconfig 可读。

### 4.4 依赖方向不会随 profile 变

不管用哪个 profile，**代码结构的依赖方向是同一套**，由构建期强制：

| 等级 | 模块 | 允许依赖 |
|---|---|---|
| L0 | `spi` / `spec` | 契约层之间（无框架依赖、无厂商 SDK） |
| L1 | `core` | L0 + L2（框架实现出口） |
| L2 | `adapter` | L0（**唯一**允许直接引用厂商 SDK 的层） |
| L3 | `runtime` / `server` / `starter` / `config` | L1 + L2 + L4 + **同层** |
| L4 | `bi` / `e2e` | L3 |

**同层依赖是允许的** —— 同一层内的模块是**并列**关系而非上下级。
例如 `server` 依赖 `starter`：端口装配的配置绑定与注册表装配只在 `starter` 实现一份，
`server` 复用它而不是另写一套（另写会让两条部署路径的端口选型行为漂移）。
同层内部的**环**由另一条规则拦住。

**双重强制**：

- Maven Enforcer 拦「某坐标在本模块里不许出现」
- `LayerDependencyGuard` + `LayerDependencyGuardRealGraphTest` 直接解析**真实的 `pom.xml`**，
  拦「某模块依赖了它不该依赖的层」与「依赖成环」

> 后者必须读真实 pom —— 一份独立维护的依赖清单很快就会与现实漂移，
> 漂移之后这道守护守护的是一个已经不存在的图形。

### 4.5 新增实现必须过契约测试门禁

契约测试的价值在于「同一端口的多个实现通过同一组断言」，
但这有前提 —— **所有实现都真的跑了那组断言**。

新增实现时最容易发生的事：实现写完了、编译过了、单测也过了，
但**没人把它加进契约测试的参数清单**。
后果：新实现的行为与其它实现不一致，而**没有任何测试会失败**。

平台对此有**装配期门禁**（见 [接入手册 §六](onboarding-guide.md)）。

门禁的用法是「先登记已通过契约测试的实现，再装配」：

```java
PortContractGate gate = new PortContractGate();
DefaultPortRegistry registry = new DefaultPortRegistry(gate);

// 契约测试跑完，登记「哪个实现通过了断言」
gate.markVerified("message.bus", "message.bus.kafka");

// 装配时：未通过契约测试的实现不得进入装配
PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);
```

> **注意**：`DefaultPortRegistry` 的无参构造**不启用**门禁 ——
> 那会让每个单测都不得不先登记「已验证」，
> 门禁会变成噪音，久而久之就被绕过。
> 门禁由**生产装配路径**显式启用。

### 4.6 端口实现由部署配置选择

端口契约（`spi`）、实现（`adapter`）、解析（`core`）三段式已完整落地，
**15 个端口共 36 个实现**，每个实现都跑过对应端口的契约测试。

**端口解析已接入生产装配路径** —— 启动时按部署配置装配端口实现 Bean，
并把选型结果记进装配快照。

**两条部署路径都生效**：

| 部署形态 | 装配路径 |
|---|---|
| 平台自身部署 | `agent-platform-server` |
| 业务工程嵌入 | `agent-platform-starter` |

两条路径共用同一份端口装配实现 —— 同一个 `agent.yaml` 在两种形态下
连同一个后端，不会因为「跑在平台上还是嵌在业务里」而漂移。

**配置位置**：应用配置文件的 `agent-platform.ports.*`：

```yaml
agent-platform:
  ports:
    message-bus:
      implementation: message.bus.kafka
      options:
        message.bus.kafka:
          bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS}
    knowledge-retriever:
      implementation: knowledge.retriever.pgvector
      options:
        knowledge.retriever.pgvector:
          jdbc-url: ${VECTOR_JDBC_URL}
          vector-dimension: "1024"
```

**三条运维须知**：

1. **键名把端口标识的点号换成横线**：`message-bus` ↔ `message.bus`。
2. **凭据仍走环境变量**：上面的 `${KAFKA_BOOTSTRAP_SERVERS}` 是**变量名**，
   值由运行环境注入 —— 与 §4.1 的原则一致，端口配置也不例外。
3. **配错了会在启动时失败，不会静默**：

| 配置问题 | 现象 |
|---|---|
| 实现标识不存在 | 启动失败，消息含端口标识与实现标识 |
| 实现缺必需参数 | 启动失败，消息列出缺哪个参数 |
| 实现依赖不可达 | **切到降级实现**，快照标记 `degraded=true` |

**降级必须能被看见**：装配快照记录每个端口的落点与降级事实。
「为什么这次装配用的是内存消息总线而不是 Kafka」，看快照就有答案。

**第四条须知 —— 配置生效的最后一环（能力侧桥接）**：

装配期有一条能力侧桥接链路，把「端口解析出的实现」接到「能力实际使用的注册表」上。
**端口配置生效与否，看快照的 `portBindings` 段**：

```json
"portBindings": [
  {
    "portId": "knowledge.retriever",
    "implementationId": "knowledge.retriever.pgvector",
    "capabilityId": "rag.generic",
    "bindingTarget": "知识检索后端注册表"
  }
]
```

| 快照现象 | 含义 | 处理 |
|---|---|---|
| `portResolutions` 里不是你配的实现 | 端口解析选错了 | 核对实现标识拼写与优先级 |
| `portResolutions` 对、`portBindings` 空 | 该端口在能力层无落点 | 确认这个端口是否该挂到运行期能力上 |
| `portBindings` 对、运行期行为仍是旧后端 | 能力配置写的是具名值，绕过了端口选中的实现 | 把 `rag.generic.provider` / `memory.longterm.store` 改回中性取值（`default` / `IN_MEMORY`） |

**运维要点**：能力配置里的 `provider` / `store` 是**封闭枚举**，
端口实现标识写不进去 —— 端口选中的实现占据的是「中性槽位」。
因此**部署配置与能力配置各管一件事**：部署配置选实现，能力配置选「用不用中性槽位」。

详见 [接入手册 §六](onboarding-guide.md)。

---

## 五、常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 启动报「未知的部署单元 profile」 | 配置值拼错了 | 用 `default` 或 `layer-by-layer` |
| 拓扑接口的 `layerToUnit` 少了某层 | profile 装配异常 | 查启动日志；层归属不变式在构造期就会失败 |
| 编排起不来，报健康检查失败 | 宿主机端口被占 | `docker compose ps` 看状态；换端口映射 |
| BI 应用健康但取数报口径错误 | 本体定义与演示数据不一致 | 检查 `docker/init/` 是否重新执行过 |
| 装配报「以下实现未通过契约测试」 | 新增实现没进契约测试清单 | 把实现加进对应端口的契约测试参数清单 |
| 装配报「向量维度不匹配」 | 实现声明的维度与定义要求不符 | 对齐 `PortCapability.VECTOR_DIMENSION` |
| 装配报「端口实现未注册」 | 部署配置的实现标识拼错了 | 对照接入手册 §六的实现全表核对标识 |
| 装配报「缺少必需参数」 | 端口实现的依赖参数没配全 | 按报错列出的参数名补 `options` |
| 端口配了但能力行为没变 | 能力配置写了具名后端，绕过了端口选中的实现 | 把 `rag.generic.provider` / `memory.longterm.store` 改回中性取值（`default` / `IN_MEMORY`）；并核对快照 `portBindings` 段 |
| 改了 pom 的依赖方向后构建失败 | Enforcer 或分层守护拦住了 | 这是预期行为 —— 依赖方向是硬约束 |
| 沙箱装配失败 | Docker daemon 与 K8s 集群都不可达 | 启动 Docker 服务，或检查 kubeconfig |
| `docker compose build` 长时间无输出 | 在下载基础镜像（`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`），不是卡死 | `docker compose build --progress=plain` 看进度；若卡在 `transferring context` 且数值很大，说明 `.dockerignore` 失效了 —— 正常应在 1 MB 以内 |

---

## 六、上线检查清单

- [ ] `mvn clean install` 全绿，0 失败
- [ ] `openspec validate --specs --strict` 33/33 通过
- [ ] 部署 profile 已按运维规模选定，写错会启动报错
- [ ] `GET /api/v1/deployment/topology` 返回 17 层完整映射
- [ ] 凭据全部走环境变量，配置文件里无明文
- [ ] `BI_ALLOW_PLAINTEXT_SECRETS` 已关闭
- [ ] 沙箱后端可达（`docker version` / `kubectl version` 能成功）
- [ ] 健康检查端点已被探活系统采集
- [ ] 新增的实现已过契约测试并登记门禁
- [ ] 装配快照的 `portBindings` 段符合预期 —— 端口选中的实现确实接到了对应能力
- [ ] 已知限制清单已评审（见 [known-limitations.md](known-limitations.md)）

---

## 相关文档

- [接入手册](onboarding-guide.md) —— 怎么在工程里用上 17 层能力
- [17 层逐层讲解](layers/README.md) —— 每层解决什么问题、怎么改
- [二次开发指南](secondary-development.md) —— 怎么写厂商实现、接自有数据源
- [已知限制清单](known-limitations.md) —— 本期不覆盖什么
- [架构方案 §A.0](agent-platform/AI原生应用17层架构落地方案.md) —— 分层 ≠ 部署单元
- [ADR-0007](adr/ADR-0007-layering-vs-deployment-unit.md) —— 部署 profile 的决策依据
