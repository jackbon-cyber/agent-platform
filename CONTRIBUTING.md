# 贡献指南

感谢你愿意为这个项目付出时间。这份文档说明**怎么提 PR**、**代码要遵守什么约束**，
以及**为什么这些约束不能商量**。

---

## 30 秒版

```bash
git clone <your-fork-url> agent-platform
cd agent-platform
mvn clean install          # 必须全绿，否则 CI 也会红
git checkout -b feature/your-change
# ... 改代码 + 补测试 ...
mvn clean install          # 提交前自己先跑一遍
git push origin feature/your-change
```

---

## 环境要求

| 依赖 | 版本 | 校验命令 |
|---|---|---|
| JDK | 21 | `java -version` |
| Maven | 3.9+ | `mvn -v` |

**不需要 Docker。** 单元测试全部离线运行；只有 `*IntegrationTest`（Kafka / RocketMQ / pgvector）
需要 Docker —— 它们用 Testcontainers，**在本地没装 Docker 时会被跳过而不是失败**。
CI 里这些集成测试会真实启动容器。

---

## 三条硬约束（违反会被 CI 拒绝）

### 1. 端口契约只能加，不能改

`agent-platform-spi/` 是**所有实现方的共同契约**。一旦发布，
改动它意味着**所有下游实现方同时失效**。

要新增能力维度 → 加 `PortCapability` 的新常量，**不改已有常量**。
要改端口方法签名 → 那是破坏性变更，需要 ADR 说明。

### 2. 厂商 SDK 只能出现在 `agent-platform-adapter/`

`spi` 层由 **Maven Enforcer + 字节码扫描**双重保证不被厂商 API 污染。
在 `spi` 或 `core` 里 import 任何厂商 SDK，构建会直接失败。

这条约束是整个架构的地基：
> 业务代码换厂商时零改动，靠的就是 `spi` 里没有厂商类型。

### 3. 降级必须显式

每个端口都要有**语义正确的降级实现**，且降级状态在三处可见：
装配期（`AssemblySnapshot`）、运行期（`port.degraded` 指标）、端口自身（`PortCapability.DEGRADED`）。

**静默降级比直接失败更危险** —— 线上悄悄降级了没人知道，
业务方看到的只是「答案变差了」，直到用户投诉才排查出来。
详见 [ADR-0002](docs/adr/ADR-0002-degradation-must-be-visible.md)。

---

## 代码规范

### 命名

| 规则 | 正确 | 错误 |
|---|---|---|
| 不用拼音 / 拼音英文混排 | `DiscountPromotion` | `DaZhePromotion` |
| Boolean 字段不加 `is` 前缀 | `deleted`、`enabled`、`paid` | `isDeleted` |
| 常量全大写下划线 | `MAX_RETRY_COUNT` | `maxRetryCount` |
| 包名小写、无下划线 | `message.bus.kafka` 的类名部分 | `MessageBus_Kafka` |

### 魔法值

字符串、数字、状态码、**表名、缓存 key 前缀、MQ topic** 一律常量化或枚举化。
魔法值散落在业务逻辑里，等于把「这个 3 是什么」写成谜语。

### 异常

- 自定义异常继承 `RuntimeException`
- **禁止 `catch (Exception)` 后吞掉** —— catch 块必须记日志或抛出
- **禁止在 `finally` 里 `return`** —— 它会吞掉 try 块里的异常

### 日期与金额

- 日期格式化用 `yyyy`（小写），**禁止 `YYYY`** —— 大写 `Y` 是「周年」不是「年」
- 金额/精度敏感数值用 `BigDecimal`，**禁止 `double` / `float`**

### 集合与并发

- `new HashMap<>(16)` —— 必须指定初始容量
- **禁止在 `foreach` 里 `remove` / `add`** —— 用 `Iterator` 或 `removeIf`
- 线程池用 `ThreadPoolExecutor` 显式创建或交给框架管，
  **禁止 `Executors.newFixedThreadPool`**（无界队列，任务堆积会 OOM）

### 方法长度

方法体 **不超过 80 行**。超了就按「可独立命名的业务动作」提取私有方法 ——
一个方法做三件事，说明它该是三个方法。

### 注释

**注释解释「为什么」，不解释「是什么」。**

```java
// 差：递增计数器
counter++;

// 好：计数器在重试时也要递增 —— 用它判断是否该放弃重试
counter++;
```

公共方法必须有 Javadoc（`@param` / `@return` / `@throws`）。

---

## 分层依赖（不可跨越）

```
Controller → Service → Repository
Controller → DTO
Service    → DTO / Entity / Repository
Repository → Entity
```

- **Controller 不能直接注入 Repository**
- **Entity 不能直接暴露给 Controller** —— 必须经过 DTO
- **Repository 不能依赖 Service**

`core` 只做装配与路由，**不放业务实现**。

---

## 测试要求

**新增的公共方法/类必须同时给出单元测试**，至少包含：
- 一条 **happy path**
- 一条 **失败路径**（参数非法、依赖不可用、或异常传播）

只测 happy path 的测试等于没测 —— 它证明代码能跑，不证明代码不会错。

**测试要断言「为什么」，不是「是什么」**：

```java
// 差：断言实现细节，改实现就红
assertThat(provider.id()).isEqualTo("model.provider.http");

// 好：断言行为契约
assertThatThrownBy(() -> register(null, MODEL_ID))
    .isInstanceOf(IllegalArgumentException.class)
    .hasMessageContaining("网关");
```

---

## 提交信息

用 Conventional Commits，**写清楚「为什么」而不是「改了什么」**：

```
feat: bridge the platform model providers into the framework model registry

The platform's own model implementations implement ModelProviderPort, but
agent execution goes through the framework's ModelRegistry, and no
main-source code called ModelRegistry.register. The two paths were never
connected, so a custom base URL could not be configured and the degraded
model never answered.

Model identifiers and provider identifiers are different namespaces --
mixing them makes the gateway report every provider as unavailable.
```

不接受的写法：`update`、`fix bug`、`改了点东西`。

---

## 提 PR 之前

```bash
mvn clean install
```

**必须全绿。** 本地红了还提 PR，是把自己的问题推给审查者。

提交信息里请说明：
1. **改了什么**
2. **为什么**（这比第 1 点重要）
3. **怎么验证的**（跑了哪些测试、看了什么输出）
4. **有没有破坏性变更**（改了 SPI 契约的话，这一条必须有）

---

## 需要 ADR 的改动

以下改动**必须**先写 ADR（`docs/adr/ADR-XXXX-*.md`），再写代码：

- 改动**端口契约**（`spi` 层）
- 改动**分层依赖方向**
- 改动**降级语义**
- 引入**新的第三方依赖**（尤其是厂商 SDK）

ADR 的格式照抄现有的 10 篇：**背景 / 选项表 / 决策 / 理由 / 代价 / 否决理由**。
其中「**否决理由**」是最容易被漏掉、也最有价值的部分 ——
它记录了「我们考虑过但没选」的方案，防止半年后有人重新提出同一个想法。

---

## 架构文档

改动涉及以下位置时，**同步更新文档**（CI 不会替你做，但审查者会看）：

| 改了什么 | 要更新哪 |
|---|---|
| 某一层的能力/边界 | `docs/layers/LXX-*.md` |
| 一个架构决策 | `docs/adr/` 新增一篇 |
| 部署方式 / 配置项 | `docs/operations-manual.md`、`docs/deployment-runbook.md` |
| 已知限制 | `docs/known-limitations.md` |
| 新增端口实现 | `PortImplementationCatalog`（**登记不进去 = 装不上**） |

---

## 行为准则

详见 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)。
