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
