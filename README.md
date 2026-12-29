# AI 原生应用平台 —— 企业级脚手架

以 **17 层可插拔架构** 为骨架的企业级 AI 应用脚手架。核心主张：把每一层的技术选型变成**可替换的端口**，让企业拿一套骨架就能对接自己的技术栈。

配套示范应用 **智能问数（BI）**：自然语言提问 → 意图识别 → 澄清 → 编排 → 取数 → **带溯源与置信度的结果**。

---

## 这个骨架解决什么问题

企业做 AI 应用时，90% 的架构决策是重复的：消息队列选哪个、模型怎么接、向量库怎么存、配置怎么管、扫描失败怎么办。绝大多数项目的答案是「各选各的」，于是每个项目都要重新踩一遍坑，且无法互相复用。

这个骨架把这些决策**收敛成 17 组端口契约**：

- **换实现不改业务代码** —— 换 Kafka、换 pgvector、换模型厂商，只加一个 `adapter`，业务层零改动
- **降级必须显式** —— 每个端口都有降级实现，且降级状态在装配期与运行期都可见，不存在「线上悄悄降级了没人知道」
- **零厂商 SDK 泄漏** —— `spi` 层由 Enforcer + 字节码扫描双重保证不被厂商 API 污染

---

## 快速开始（10 分钟）

### 前置条件

| 依赖 | 版本 | 检查命令 |
|---|---|---|
| JDK | 21 | `java -version` |
| Maven | 3.9+ | `mvn -v` |
| Docker Desktop | 4.x（带 Compose v2） | `docker compose version` |
| PostgreSQL 客户端 | 16（可选，用于手工验证） | `psql --version` |

### 第 1 步：拉起依赖（3 分钟）

```bash
cd agent-platform/agent-platform-bi/docker
docker compose up -d
```

启动顺序由 `depends_on: condition: service_healthy` 强制：PostgreSQL(pgvector) → Redis → RabbitMQ → platform → bi。**不需要 sleep 猜时间。**

首次启动时 `init/` 下的脚本会自动执行（建表 + 灌演示数据 + 建只读账号 + **口径自检**）。

### 第 2 步：验证环境健康（1 分钟）

```bash
cd agent-platform/agent-platform-bi
pwsh -File scripts/health-check.ps1
```

预期输出：

```
=== BI 演示环境健康检查 ===

[1/6] Docker 环境
  [PASS] docker 可用
...
[5/6] 只读账号权限
  [PASS] bi_reader 无写权限
[6/6] 服务健康端点
  [PASS] 平台服务就绪
  [PASS] BI 应用就绪

=== 检查汇总 ===
  检查项: 18
  失败项: 0

全部检查通过，可以开始演示。
```

这一脚本检查的不只是「容器活着吗」，还包括**演示数据与口径是否一致**、**只读账号是否真的没有写权限** —— 后者是「可执行 SQL 走只读账号」这条约束的真正落点。

### 第 3 步：跑通一次取数（3 分钟）

```bash
# 直接查库，核对「口径」到底是什么
docker exec agent-platform-postgres psql -U postgres -d agent_platform_bi -c \
  "SELECT region, SUM(amount_paid - refund_amount) AS 销售额
   FROM sales_order
   WHERE status = 'PAID' AND quarter = '2026Q1'
   GROUP BY region ORDER BY 销售额 DESC;"
```

预期：

```
  region |  销售额
---------+----------
 华东区 | 38800000
 华北区 | 22500000
 华南区 | 11950000
```

然后调 BI 应用（服务端口 8081）：

```bash
curl -s http://localhost:8081/api/bi/query \
  -H 'Content-Type: application/json' \
  -d '{
        "metricId": "total_sales_amount",
        "dimensions": ["quarter", "region"],
        "slots": {"region": "华东区", "quarter": "2026Q1"}
      }'
```

响应中会带**溯源信息** —— 这是这个示范应用与「随便写个 SQL 查一下」的本质区别：

```json
{
  "sql": "SELECT SUM(amount_paid - refund_amount) AS metric_value, region FROM sales_order WHERE region = '华东区'",
  "metrics": ["total_sales_amount"],
  "dimensions": ["quarter", "region"],
  "tables": ["sales_order"],
  "caliberVersion": "1.0.0",
  "confidence": 0.92,
  "lowConfidence": false,
  "suggestion": ""
}
```

看到 `caliberVersion` 就知道这个数字是**哪一版口径**算出来的；看到 `metrics` 就知道它**不是**别的指标。

> **口径即 SQL**：本体的口径表达式 `SUM(amount_paid - refund_amount) WHERE status = 'PAID'` 直接成为生成的 SQL —— 语义层里**不存在第二份口径**。这就是「同一个指标只有一种口径」的技术含义。

**也可以不用手写请求体**，直接看语义层里有什么：

```bash
curl -s http://localhost:8081/api/bi/catalog
```

### 第 4 步：看看护栏拦住了什么（2 分钟）

**注入防护** —— 把带引号的载荷塞进过滤值：

```bash
curl -s http://localhost:8081/api/bi/query \
  -H 'Content-Type: application/json' \
  -d '{"metricId":"total_sales_amount","dimensions":["region"],"slots":{"region":"华东区'"'"'; DROP TABLE sales_order; --"}}'
```

返回的 SQL 里，载荷被**转义成字面量的一部分**（`''`），不构成语句终止符。

**只读保障** —— 即便应用层护栏被绕过，数据库侧的 `bi_reader` 账号也**没有写权限**（双重防线，第一道在数据库）：

```bash
docker exec agent-platform-postgres psql -U bi_reader -d agent_platform_bi -c \
  "INSERT INTO sales_order (amount_paid, refund_amount, status, region, quarter, order_time) VALUES (1,0,'PAID','测试','2026Q1',NOW());"
# ERROR:  permission denied for table sales_order
```

### 第 5 步：读文档（1 分钟）

| 文档 | 内容 |
|---|---|
| **[docs/operations-manual.md](docs/operations-manual.md)** | **操作手册 —— 手把手：部署平台 → 接入自己的 AI Agent → 上线**（先看这份） |
| [docs/onboarding-guide.md](docs/onboarding-guide.md) | 接入手册：十分钟接入 17 层能力（偏开发视角） |
| [docs/deployment-runbook.md](docs/deployment-runbook.md) | 部署手册：裸机 / K8s 部署路线、生产注意事项、上线检查清单 |
| [docs/layers/](docs/layers/) | 17 层逐层讲解：解决什么问题 / 职责边界 / 企业怎么改 + 常见坑 |
| [docs/secondary-development.md](docs/secondary-development.md) | 二次开发：加一个端口实现 / 加一个业务 Skill / 接自有数据源 |
| [docs/known-limitations.md](docs/known-limitations.md) | 本期不覆盖的能力与原因 |
| [docs/adr/](docs/adr/) | 10 篇架构决策记录（选项 / 选定 / 理由 / 否决理由 / 代价） |

---

## 参与贡献

| 文件 | 内容 |
|---|---|
| [CONTRIBUTING.md](CONTRIBUTING.md) | **提 PR 指南** —— 三条硬约束、代码规范、测试要求、什么改动需要 ADR |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | 贡献者行为准则 |
| [SECURITY.md](SECURITY.md) | 安全策略、漏洞报告通道、**平台保证什么 / 不保证什么** |
| [LICENSE](LICENSE) | Apache License 2.0 |

三条硬约束（违反会被 CI 拦下）：

1. **端口契约只能加，不能改** —— 改它等于让所有下游实现方同时失效
2. **厂商 SDK 只能出现在 `adapter/`** —— Enforcer + 字节码扫描**构建期**强制
3. **降级必须显式** —— 静默降级比直接失败更危险

---

## 架构说明

### 17 层能力与端口契约

平台的每一层都对应**一组端口契约**，放在 `agent-platform-spi/`。
业务代码只依赖契约，不依赖任何实现：

| 层 | 端口标识 | 职责 | 生产实现 | 降级实现 |
|---|---|---|---|---|
| L01 | —（流量入口，非端口） | 流量入口与租户识别 | HTTP 入口 | 本地入口 |
| L02 | —（Agent API，非端口） | Agent 对外 API | HTTP 适配 | 本地适配 |
| L03 | `message.bus` | 异步消息 | Kafka / RocketMQ | 文件 / 内存 |
| L04 | `intent.resolver` | 意图识别与路由决策 | 规则表 | 兜底解析器 |
| L05 | `orchestration.subagent` | 子智能体执行 | 进程内子智能体 | 降级执行器 |
| L06 | `orchestration.skill` | 技能执行 | 内存技能执行 | 降级执行器 |
| L07 | `model.provider` | 模型路由与降级链（端口消费方） | HTTP（OpenAI 兼容） | 固定响应 |
| L08 | `model.provider` | 模型补全（端口实现方） | HTTP（OpenAI 兼容） | 固定响应 |
| L09 | `orchestration.mcp` | MCP 工具调用 | MCP 客户端 | 降级调用器 |
| L10 | `knowledge.retriever`<br>`knowledge.indexer` | 知识检索与索引 | pgvector / Chroma / HTTP | 本地词形匹配 / 内存索引 |
| L11 | `memory.semantic` | 语义记忆 | pgvector / Mem0 | 内存语义记忆 |
| L12 | `config.source` | 配置来源 | HTTP 配置源 | 文件配置源 |
| L13 | `config.registry` | 注册中心 | HTTP 注册中心 | 本地注册表 |
| L14 | `eval.dataset`<br>`eval.judge` | 评估 | 文件数据集 / HTTP 评审 | 本地数据集 / 规则评审 |
| L15 | `security.threat` | 威胁扫描 | HTTP 扫描器 | 本地规则扫描 |
| L16 | `audit.sink` | 审计留痕 | 文件审计 / 本地库 | 本地审计 |
| L17 | `metrics.source` | 指标采集与弹性伸缩 | Prometheus | 本地指标 |

> 表中的端口标识是 `agent-platform-spi/` 里的**契约常量**，
> 例如 `ModelProviderPort.PORT_ID = "model.provider"`。
> 标注「非端口」的层是**入口层** —— 它们没有可替换的实现边界，因此不占端口。
>
> **L07 与 L08 共用 `model.provider`**：第 7 层是端口的**消费方与路由方**
> （模型路由、降级链、限流），第 8 层是端口的**实现方**（模型服务本体）。
> 一个端口可以有多个消费方，但只有一个归属实现边界 —— 所以它不额外占一个端口。
>
> **L11 的情景记忆不是端口**：`EpisodicStore` 是能力侧 SPI 契约（`spi.memory`），
> 平台上没有独立的部署期实现选择，因此**不声明 `PORT_ID`**，
> 也不在端口清单里占位；部署期可替换的记忆存储边界是 `memory.semantic`。
>
> 逐层的详细讲解（解决什么问题 / 职责边界 / 企业怎么改 + 常见坑）见 **[docs/layers/](docs/layers/)**。

### 三层分离

```
        spi                 ← 只放契约。零框架依赖、零厂商依赖
         ↓
     adapter               ← 只放实现。唯一允许引用厂商 SDK 的地方
         ↓
       core                 ← 只做装配与路由。不含业务实现
         ↓
   runtime / server / starter / maven-plugin   ← 三条生产装配路径
```

依赖方向**单向**，由 **Maven Enforcer 在构建期强制** ——
违反分层不是「代码评审时被发现」，而是「构建失败」。

### 装配期的四条原则

1. **注册 ≠ 启用** —— 注册表里有全部能力，装配时只装配定义**显式声明过**的那几项
2. **降级必须可见** —— 装配快照记录每个端口的落点，运行期暴露 `port.degraded` 指标
3. **端口选择有四级优先级** —— 定义声明 → 部署配置 → 能力要求 → 端口默认
4. **装配快照可追溯** —— 每次装配存下生效能力、模型、端口落点、时间

### 关键设计决策（ADR）

12 篇 ADR 记录了每个关键取舍的**选项 / 选定 / 理由 / 否决理由 / 代价**：
| ADR | 决策 |
|---|---|
| [0001](docs/adr/ADR-0001-port-in-spi.md) | 端口契约放在 `spi` 层 |
| [0002](docs/adr/ADR-0002-degradation-must-be-visible.md) | 每个端口必带降级实现，且降级显式可见 |
| [0003](docs/adr/ADR-0003-capability-probing.md) | 能力按可用性探测，而非「可执行文件在 PATH 里」 |
| [0004](docs/adr/ADR-0004-config-driven-implementation-selection.md) | 实现选择由配置驱动 |
| [0005](docs/adr/ADR-0005-port-naming-convergence.md) | 端口命名收敛 |
| [0006](docs/adr/ADR-0006-enforcer-vendor-ban.md) | 用 Enforcer 禁止厂商依赖泄漏 |
| [0007](docs/adr/ADR-0007-layering-vs-deployment-unit.md) | 分层与部署单元分离 |
| [0008](docs/adr/ADR-0008-ontology-reverse-extraction.md) | 本体反向提取 |
| [0009](docs/adr/ADR-0009-bi-ontology-validation.md) | BI 本体校验 |
| [0010](docs/adr/ADR-0010-xinchuang-abstract-only.md) | 信创只做抽象，不做具体适配 |
| [0011](docs/adr/ADR-0011-mind-state-ports.md) | 心智状态的端口化 |
| [0012](docs/adr/ADR-0012-agent-execution-unit.md) | Agent 执行单元：执行事实与一致性边界 |

### 执行单元（Execution Unit）

一次 Agent 执行的**短期事实与一致性边界**，与长期记忆（第 11 层心智状态）严格分工：

| 保证 | 做法 |
|---|---|
| 外部副作用至多发生一次 | 跨重试稳定的幂等键 + 调用边界拦截 |
| 超时不误判为失败 | 超时记为**结果未知**，禁止自动重放，必须先查证或转人工 |
| 重启可续跑 | 检查点 + 调用流水取并集，已成功步骤绝不重跑 |
| 终态不可逆 | 迟到回调只留痕，不改结论 |
| 事件不丢 | 事务性发件箱（至少一次投递，消费方按事件标识去重） |
| 高危动作有人把关 | 人工审批门禁：有效批准才放行，决定不可逆，批准不破防重 |
| 可观测但不泄露 | 默认脱敏 + 压缩哈希；提示词只记版本标识 |

接入面（全部在 `spi`）：

| 组件 | 作用 |
|---|---|
| `IdempotentInvocation` | 包裹外部调用，跨重试稳定去重 |
| `ApprovalGate` + `ApprovalStore` | 执行前门禁；REST 入口 `/api/v1/approvals` |
| `StaleCallScanner` / `LateArrivalHandler` | 恢复扫描与迟到处置（扫描默认关闭，只分流不重放） |
| `ExecutionMetricsExporter` | 执行度量接入 Micrometer，未知与超时独立成指标 |
| `EvalSampleFactory` | 失败调用导出为回归样本（默认脱敏） |
| `EvalSampleSink` + `EvalDatasetPort.save` | 失败自动沉淀为带模型/提示词版本归因的 Eval 样本；文件与内置适配器均支持按标识合并写入 |
| `PromptVersion` | 追踪中记录提示词版本标识与摘要 |

---

## 项目结构

```
agent-platform/
├── agent-platform-spi/          # 零框架依赖的能力契约（17 组端口）
├── agent-platform-spec/         # AgentSpec 声明与校验
├── agent-platform-adapter/      # 端口实现（唯一允许引用厂商 SDK 的地方）
├── agent-platform-core/         # 装配与路由（PortRegistry / AssemblySnapshot）
├── agent-platform-runtime/      # 会话、租户、存储实现
├── agent-platform-server/       # 平台服务聚合
├── agent-platform-bi/           # 智能问数示范应用
└── docs/
    ├── layers/                  # 17 层逐层讲解
    ├── adr/                     # ADR-0001 ~ ADR-0010
    ├── secondary-development.md
    └── known-limitations.md
```

**三层分离是这套骨架的核心**：`spi` 只放契约、`adapter` 只放实现、`core` 只放装配。依赖方向由 Maven Enforcer 在构建期强制。

---

## 常见问题

**Q：启动失败，提示端口被占用？**
改 `docker-compose.yml` 里的端口映射（如 `"5433:5432"`），或先 `docker compose down` 清掉旧容器。

**Q：改了演示数据，怎么重置？**
```bash
pwsh -File scripts/reset-demo-data.ps1
```
Docker 的 `init/` 脚本只在数据卷**为空**时执行，重启不会重新灌数据 —— 这个脚本会显式重置并重新做口径自检。

**Q：口径自检报错了？**
说明演示数据与本体里的口径定义对不上了。这是**故意让它失败**的 —— 静默产出一个对不上的数字，比启动失败危险得多。请检查 `docker/init/02-demo-data.sql` 与本体里的 `total_sales_amount` 口径。

**Q：换消息队列 / 向量库要改多少代码？**
只改 `adapter` 模块。业务层与契约层零改动。参见 [二次开发指南](docs/secondary-development.md)。

**Q：能只跑单元测试、不起 Docker 吗？**
```bash
cd agent-platform
mvn test
```
全部单测不依赖 Docker。
