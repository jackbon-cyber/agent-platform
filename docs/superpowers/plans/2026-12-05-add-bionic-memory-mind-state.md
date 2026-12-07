# 仿生记忆 · 心智状态层 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在底座 `agent-platform` 与应用 `voice-companion` 两侧落地「心智状态」层与「意图驱动召回」，使记忆系统从「只做检索」升级为「先判断再检索」。

**Architecture:** 底座立权威端口契约（3 个新 PORT_ID）+ 2 张新表 + 4 个实现（含降级）；应用侧按同一份语义自建契约对齐实现，改造召回入口使检索输入由用户原话变为结构化意图，并新增离线状态提炼与四道治理闸。两仓**不引入 jar 依赖**，靠契约对齐文档 + 双向一致性测试保持一致。

**Tech Stack:** Java 21 / Spring Boot 3.x / JUnit 5 / AssertJ / Flyway 迁移脚本 / PostgreSQL(pgvector) + H2(测试) / Maven 多模块

**Spec:** `D:\myproject\openspec\changes\add-bionic-memory-mind-state\`（proposal.md / design.md / specs/ / tasks.md）

---

## Global Constraints

以下约束对**每一个任务**都生效，逐字适用于所有实现：

- **既有 14 个能力 ID 与既有 16 个 PORT_ID 一律不得改动**（`memory.shortterm` / `memory.working` / `memory.longterm` / `memory.episodic` / `rag.generic` / `rag.ontology` / `sandbox` / `skills` / `mcp.client` / `mcp.server` / `tracing` / `permission` / `multiagent` / `message.bus` / `model.provider` / `knowledge.retriever` / `knowledge.indexer` / `memory.semantic` / `intent.resolver` / `config.source` / `config.registry` / `audit.sink` / `metrics.source` / `eval.dataset` / `eval.judge` / `security.threat` / `orchestration.mcp` / `orchestration.skill` / `orchestration.subagent`）—— 守护测试 `PortIdentifierConsistencyTest` 会拦截。
- **新增能力标识**：`memory.mindstate`。能力标识全表由 **14 项变为 15 项** —— 既有 14 项一字不改，新增 1 项。**新增端口标识**：`memory.mindstate`、`memory.intent`、`memory.provenance`。四者必须同时出现在 SPI 契约的 `PORT_ID`、`PortImplementationIds.byPort()`、`ContractVerificationCatalog.verified()` 三处；新增能力标识必须同时出现在 `CapabilityConfigSchema`、spec/spi 两份 README 的 `capability-ids` 区块、`capability-ids.txt` 资源文件与 README 配置键表中。
- **新增实现标识**（形态 `<端口标识>.<后缀>`）：`memory.mindstate.pgvector`、`memory.mindstate.in-memory`、`memory.intent.llm`、`memory.intent.fallback`。
- **契约模块零依赖**：`agent-platform-spi` 的新增类只允许 JDK 类型 + 平台自身 `spi.port` 包。禁止出现 JDBC / pgvector / HTTP 客户端 / Spring / 任何厂商 SDK 类型。构建期 `Enforcer` 门禁会拦截。
- **降级实现必须声明** `PortCapability.DEGRADED = "true"`（键名常量取自 `PortCapability.DEGRADED`，不得写字面量 `"degraded"`）。
- **降级实现不得声明** `PortCapability.VECTOR_DIMENSION`。
- **新增能力的端口实现标识必须以端口标识为前缀** —— 守护测试 `implementationIdsMustBePrefixedByTheirPortId` 会拦截。
- **方法体不超过 80 行**；超出的按「可独立命名的业务动作」提取私有方法。
- **命名**：完整英文单词组合，禁止拼音；Boolean 字段禁止 `is` 前缀；常量全大写下划线分隔；枚举成员全大写。
- **魔法值常量化**：字符串 / 数值 / 状态码不得直接硬编码在业务逻辑中。
- **日期格式化**用 `yyyy-MM-dd HH:mm:ss`（小写 `yyyy`），禁止 `YYYY`。
- **金额与精度敏感数值**用 `BigDecimal`，禁止 `double` / `float`（本变更涉及「置信度」时，置信度**允许** `double`，因为既有 `CompanionMemory` 与 `MemoryRecord` 已用 `double confidence`，保持一致）。
- **catch 块必须记日志或抛出**，禁止吞掉异常。
- **集合初始化指定容量**：`new HashMap<>(16)` 形式；禁止在 `foreach` 中修改集合。
- **线程池必须显式有界**：禁止 `Executors.newFixedThreadPool` / `newCachedThreadPool` 等无界工厂；用 `ThreadPoolExecutor` 显式构造。
- **零跨仓库依赖**：`voice-companion/core/cloud/pom.xml` 保持**无** `io.github.itaudio` 依赖；`agent-platform` 不得新增 `distributionManagement`。
- **既有记忆契约零改动**：`voice-companion` 的 `LongTermStore` / `MemoryRecord` / `ScopeResolver` / `Episode` / `MemoryScope` / `UserProfile` / `UserProfileStore` / `SessionMemoryOrchestrator.recall(String,String,int)` / `MemoryGroundedReplyService` / `ParallelRecallService` / `RecallFusion` —— **签名一律不变**。
- **既有评测门禁必须保持绿灯**：`MemoryRecallScorer`、`MemoryAnswerScorer` 的断言结果不得回退。
- **禁止在既有调度方法中新增 `if (实现类型 == X)` 分支**（新实现接入须零改动既有调度代码）。
- **禁止嵌套 `@GlobalTransactional`**；本变更不涉及分布式事务。
- **每个新增公共类/方法必须有单元测试**（happy path + 至少一条失败路径）。

## Review Focus

以下输入/失效模式是规格暗示、但任何任务的测试都不直接覆盖的，最可能咬人。按「最可能先咬人」排序：

1. **意图不可用时的静默退化** —— 意图推理服务挂掉，召回悄悄改用用户原话，指标变差但没人知道。必须有一处测试断言「回退被记录」，且断言**不是**「静默」。
2. **作用域越权** —— 心智状态跨用户可见。在陪伴场景下这是隐私事故。需要有测试断言「未传作用域仍强制隔离」，且断言覆盖**读取**与**写入**两个方向。
3. **心智状态被当成事实证据** —— 生成环节把「推断」当「原话」说出去，用户被误导。需要有测试断言两类条目在返回结果中可区分。
4. **降级实现产出空意图** —— 模型服务不可用时整条记忆链路静默失效。需要有测试断言降级实现仍产出结构完整、依据可查的意图。
5. **删除用户数据后残留** —— 状态删了但溯源映射还在，或反之。需要有测试断言双向清理后无残留、召回不到。
6. **契约两仓漂移** —— 应用侧实现的字段集悄悄偏离底座契约。需要双向测试（底座侧对齐文档 ↔ 应用侧实现）。
7. **意图输入里混入未来信息** —— 用了发生时间在当前时刻之后的状态。需要有测试断言时间截断。
8. **既有门禁回退** —— 召回改造把 `memory_recall` 门禁打红。需要跑既有门禁并断言其指标不回退。

---

## 路径与仓库约定

| 仓库 | worktree | 分支 |
|---|---|---|
| 底座 | `D:\myproject\.worktrees\agent-platform-mindstate` | `feature/bionic-memory-mind-state` |
| 应用 | `D:\myproject\.worktrees\voice-companion-mindstate` | `feature/bionic-memory-mind-state` |

- 底座根：`D:\myproject\.worktrees\agent-platform-mindstate`
- 应用根：`D:\myproject\.worktrees\voice-companion-mindstate`
- 应用云端模块根：`D:\myproject\.worktrees\voice-companion-mindstate\core\cloud`
- 施工单（本文档）落底座 `docs/superpowers/plans/2026-12-05-add-bionic-memory-mind-state.md`
- SDD ledger 落底座 `.superpowers/sdd/2026-12-05-add-bionic-memory-mind-state/progress.md`

### 本机环境事实（跑任何命令前先看这段，否则会误判失败）

| 事实 | 后果 | 正确做法 |
|---|---|---|
| **Docker Desktop 默认未启动** | 底座全量**必红**：`PgVectorRetrieverAdapterIntegrationTest` 整类跳过 → `knowledge.retriever.pgvector` 从未登记 → `ContractVerificationCatalogTest` 双向校验失败 | 先启动 Docker Desktop，等 `docker version` 返回 Server 版本；再跑底座全量 |
| 默认镜像源**缺** `pgvector/pgvector:pg16`，但本地镜像缓存**已有**（647MB） | testcontainers 找不到镜像 → 整类跳过 | 换源 `docker pull` 一次让本地缓存生效（`docker pull docker.m.daocloud.io/pgvector/pgvector:pg16`），之后 testcontainers 直接命中本地缓存 |
| `pwsh` **不存在**于本机 | 协议校验脚本报「无法将 pwsh 识别为 cmdlet」 | 用 `powershell -ExecutionPolicy Bypass -File core/scripts/validate-protocol.ps1` |
| `bash` 指向无 `/bin/bash` 的 WSL | SDD 脚本（`sdd-workspace` / `task-brief` / `review-package`）无法执行 | 用 `D:\Program Files\Git\bin\bash.exe` 调这些脚本 |
| `core/eval-edge-report.md` 是 **gitignore 的本地评测产物** | worktree 检出后没有它 → `test_known_limitations_referenced_paths_exist` 失败 | 从主工作树 `D:\myproject\voice-companion\core\eval-edge-report.md` 复制进 worktree（被 gitignore 覆盖，不污染提交） |
| Chroma 需手动启动，且 `mem_longterm` 集合需手工建 | `test_llm_path_e2e` 报「Chroma 不可达」或「集合不存在」 | `powershell -ExecutionPolicy Bypass -File core/scripts/chroma.ps1 start`；再用 REST 建集合（metadata **不能为空**，否则 `InvalidArgumentError`） |
| 底座全量耗时约 **31 分钟** | 其中 4 次 testcontainers 容器启动各约 2 分钟 | 留足时间；不要中途判定「卡住」 |

### 已知既有失败（**不属于本次变更，不得修**）

`core/tests/e2e/test_llm_path_e2e.py` 的两条断言（「用户A/B 的回复引用自己的记忆」→ 回复为空）在**干净的 `main` 工作树（HEAD=74a1231）上同样失败**。这是既有缺陷，与本次变更无因果关系。

**处置**：不修、不掩盖、不在本次变更中触碰该路径 —— 把既有缺陷与新变更混在一起会让回归归因失效。若要修，作为**独立变更**处理。本次交付需在 handoff 中记明这条已知红。

---

### Task 1: 底座 · 心智状态端口契约（SPI 层）

**Files:**
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/MindStatePort.java`
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/MindStateRecord.java`
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/MindStateDimension.java`
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/ProvenancePort.java`
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/IntentReasoningPort.java`
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate/ReasonedIntent.java`
- Test: `agent-platform-spi/src/test/java/io/github/itaudio/agentplatform/spi/mindstate/MindStateContractShapeTest.java`

> **修订（Task 1 审查后）**：原计划的 `MindStateCapabilityDescriptor`（枚举）**已删除**。能力键名改为**端口接口上的 `String` 常量** —— 服从仓库既有惯例（`PortCapability.java:14-17` 明写「键名须为常量… 禁止在调用方散落字面量」，且 12 个既有端口全部如此声明），不为新端口另立第二套键词汇表。详见 ledger 的 Task 1 裁决。

**Interfaces:**
- Consumes: `io.github.itaudio.agentplatform.spi.port.CapabilityAware`（提供 `PortCapability capability()`）、`io.github.itaudio.agentplatform.spi.port.PortCapability`（常量 `VECTOR_DIMENSION`、`DEGRADED`）
- Produces:
  - `MindStatePort.PORT_ID = "memory.mindstate"`
  - `ProvenancePort.PORT_ID = "memory.provenance"`
  - `IntentReasoningPort.PORT_ID = "memory.intent"`
  - `MindStateRecord(String id, String tenantId, String ownerKey, String dimension, String value, double confidence, Instant createdAt, boolean corrected)`
  - `MindStateDimension` 枚举：`EMOTION`、`RELATIONSHIP`、`PREFERENCE`、`TURNING_POINT`、`TRUST`，每成员带 `String label()`（英文标签，如 `"emotion"`）与 `fromLabel(String)`（未知标签抛 `IllegalArgumentException`，**不静默回落**）
  - `ReasonedIntent(String intentSummary, List<String> retrievalKeywords, List<String> basisStateIds, boolean degraded)`
  - `MindStatePort` 方法：`MindStateRecord upsert(MindStateRecord record)`、`List<MindStateRecord> byDimension(String dimension)`、`Optional<MindStateRecord> find(String id)`、`List<MindStateRecord> archived(int topK)`、`boolean archive(String id)`、`boolean correct(String id, String correctedBy)`、`boolean deleteAll()`、`PortCapability capability()`
  - `MindStatePort` 能力键常量：`SUPPORTED_DIMENSION_COUNT = "supportedDimensionCount"`、`SUPPORTS_CONFIDENCE_UPDATE = "supportsConfidenceUpdate"`、`SUPPORTS_EVIDENCE_RECOMPUTATION = "supportsEvidenceRecomputation"`、`DEGRADED = PortCapability.DEGRADED`
  - `ProvenancePort` 方法：`void link(String stateId, String evidenceId)`、`void unlink(String evidenceId)`、`List<String> evidenceIdsOf(String stateId)`、`List<String> stateIdsOf(String evidenceId)`
  - `IntentReasoningPort` 方法：`Optional<ReasonedIntent> reason(String currentContext, String persona, List<MindStateRecord> accessibleStates, Instant now)`、`PortCapability capability()`
  - `IntentReasoningPort` 能力键常量：`PRODUCES_STRUCTURED_INTENT = "producesStructuredIntent"`、`SUPPORTS_BASIS_ANNOTATION = "supportsBasisAnnotation"`、`REASONING_COST_LEVEL = "reasoningCostLevel"`、`DEGRADED = PortCapability.DEGRADED`

- [ ] **Step 1: 写失败测试**

`agent-platform-spi/src/test/java/io/github/itaudio/agentplatform/spi/mindstate/MindStateContractShapeTest.java`：

```java
@Test
@DisplayName("契约 心智状态三个端口标识互不相同且前缀合法")
void portIdsAreDistinct() {
    assertThat(List.of(MindStatePort.PORT_ID, ProvenancePort.PORT_ID, IntentReasoningPort.PORT_ID))
            .doesNotHaveDuplicates()
            .allSatisfy(id -> assertThat(id).contains("."));
    assertThat(MindStatePort.PORT_ID).isEqualTo("memory.mindstate");
    assertThat(ProvenancePort.PORT_ID).isEqualTo("memory.provenance");
    assertThat(IntentReasoningPort.PORT_ID).isEqualTo("memory.intent");
}

@Test
@DisplayName("契约 意图必须携带依据状态标识与检索关键词")
void intentCarriesBasisAndKeywords() {
    ReasonedIntent intent = new ReasonedIntent("需要关心对方情绪", List.of("焦虑"), List.of("state-1"), false);
    assertThat(intent.retrievalKeywords()).isNotEmpty();
    assertThat(intent.basisStateIds()).isNotEmpty();
    assertThat(intent.degraded()).isFalse();
}

@Test
@DisplayName("契约 状态维度枚举至少覆盖情绪与关系")
void dimensionsCoverCoreFacets() {
    assertThat(MindStateDimension.values())
            .contains(MindStateDimension.EMOTION, MindStateDimension.RELATIONSHIP,
                    MindStateDimension.PREFERENCE, MindStateDimension.TURNING_POINT);
}
```

**失败路径测试（同文件，必须有 —— Global Constraints 要求「happy path + 至少一条失败路径」）**：

```java
@Test
@DisplayName("契约 心智状态记录拒绝非法输入")
void mindStateRecordRejectsInvalidInput() {
    assertThatThrownBy(() -> new MindStateRecord("  ", "t", "o", "emotion", "v", 0.5d, Instant.now(), false))
            .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", "v", 1.5d, Instant.now(), false))
            .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", "v", Double.NaN, Instant.now(), false))
            .isInstanceOf(IllegalArgumentException.class);
}

@Test
@DisplayName("契约 无依据的意图不可表示 —— 空依据被拒")
void intentWithoutBasisIsRejected() {
    assertThatThrownBy(() -> new ReasonedIntent("意图", List.of("词"), List.of(), false))
            .isInstanceOf(IllegalArgumentException.class);
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-spi -Dtest=MindStateContractShapeTest`
Expected: FAIL —— 编译错误「找不到符号 MindStatePort」

- [ ] **Step 3: 实现契约**

创建上述 6 个文件。要点：

- `MindStateRecord` 用 `record`，字段顺序与括号内**逐字一致**：`String id, String tenantId, String ownerKey, String dimension, String value, double confidence, Instant createdAt, boolean corrected`。紧凑构造器中：空白 `id`/`dimension`/`value` 抛 `IllegalArgumentException`；`confidence` 必须落在 `[0.0, 1.0]`（`NaN` 亦拒）否则抛 `IllegalArgumentException`；`createdAt` 为 `null` 抛 `IllegalArgumentException`；`tenantId`/`ownerKey` 空白回落到 `"default"`（常量 `DEFAULT_TENANT_ID` / `DEFAULT_OWNER_KEY`）。
- `MindStatePort` **不得**有「按指定主体检索」的方法 —— 作用域由实现内部经存储层的作用域解析取得并强制过滤（与 `SemanticMemoryStorePort` 同一口径）。
- `MindStatePort.byDimension(String dimension)` 的契约文本**必须**明写：实现 SHALL 经 `MindStateDimension.fromLabel` 解析标签，未知标签 SHALL 抛 `IllegalArgumentException`，SHALL NOT 返回空列表冒充「该维度无记录」。
- `ReasonedIntent` 的 `retrievalKeywords` 与 `basisStateIds` 在紧凑构造器中过滤掉空白项；两者**不得**为 `null`（为 `null` 时视为空列表）；**`basisStateIds` 为空时抛 `IllegalArgumentException`** —— 「无依据的意图」在契约层不可表示。
- `IntentReasoningPort.reason(...)` 返回 **`Optional<ReasonedIntent>`**：`accessibleStates` 为空（或过滤时间截断后无可用状态）时返回 `Optional.empty()` —— 这是「没有意图」，不是「无依据的意图」。`accessibleStates` 与 `now` 是**入参**（实现不自己读存储），以便实现可测。
- `MindStateDimension` 每个枚举成员带一个 `String label`（英文标签，如 `"emotion"`），供存储层按维度分组；提供 `fromLabel(String)`，未知标签抛 `IllegalArgumentException`（**不静默回落** —— 静默回落会把状态放进错误的分组且无从诊断）。
- **能力键名声明为端口接口上的 `String` 常量**（`MindStatePort` 与 `IntentReasoningPort` 各自声明），**不得**另建能力键枚举 —— 仓库惯例是 12 个既有端口全部如此声明，`PortCapability` 的 Javadoc 明写键名必须是平台级常量、禁止散落字面量。
- 全部 6 个类只 import JDK 类型与 `io.github.itaudio.agentplatform.spi.port.*`。

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-spi -Dtest=MindStateContractShapeTest`
Expected: PASS —— Tests run: 12, Failures: 0, Errors: 0（3 条 happy path + 9 条失败路径）

- [ ] **Step 5: 提交**

```bash
git add agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/mindstate agent-platform-spi/src/test/java/io/github/itaudio/agentplatform/spi/mindstate
git commit -m "feat(spi): add mind state, provenance and intent reasoning port contracts"
```

---

### Task 2: 底座 · 标识登记与目录登记

**Files:**
- Modify: `agent-platform-spec/src/main/java/io/github/itaudio/agentplatform/spec/PortImplementationIds.java`
- Modify: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/port/PortImplementationCatalog.java`
- Modify: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/port/ContractVerificationCatalog.java`
- Modify: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/port/PortIdentifierConsistencyTest.java`

**Interfaces:**
- Consumes: Task 1 的 `MindStatePort.PORT_ID` / `ProvenancePort.PORT_ID` / `IntentReasoningPort.PORT_ID`
- Produces:
  - `PortImplementationIds.MEMORY_MINDSTATE_PGVECTOR = "memory.mindstate.pgvector"`
  - `PortImplementationIds.MEMORY_MINDSTATE_IN_MEMORY = "memory.mindstate.in-memory"`
  - `PortImplementationIds.MEMORY_INTENT_LLM = "memory.intent.llm"`
  - `PortImplementationIds.MEMORY_INTENT_FALLBACK = "memory.intent.fallback"`
  - `PortImplementationIds.MEMORY_PROVENANCE_PGVECTOR = "memory.provenance.pgvector"`
  - `PortImplementationIds.MEMORY_PROVENANCE_IN_MEMORY = "memory.provenance.in-memory"`
  - `PortImplementationIds.byPort()` 新增三个 key
  - `PortImplementationCatalog.descriptors()` 新增 6 条描述

**注**：Task 2 登记的 6 个实现标识对应的**实现类**在 Task 3–4 才创建。因此本任务的步骤顺序是：先写**会失败的**守护测试，再改登记表让守护测试在实现类缺失时编译不过 —— 所以实现类必须在 Task 2 **之前**存在。**执行顺序调整：Task 2 与 Task 3/4 合并执行**（见下方「Task 2–4 合并执行说明」）。

- [ ] **Step 1: 写失败测试**

在 `PortIdentifierConsistencyTest.java` 的 `SPI_PORT_IDS` 列表末尾追加三项：

```java
            MindStatePort.PORT_ID,
            ProvenancePort.PORT_ID,
            IntentReasoningPort.PORT_ID);
```

并追加导入 `io.github.itaudio.agentplatform.spi.mindstate.MindStatePort` / `ProvenancePort` / `IntentReasoningPort`。

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=PortIdentifierConsistencyTest`
Expected: FAIL —— 断言「SPI 里定义了的端口必须在 spec 标识表里登记」失败，missing 含 `memory.mindstate` / `memory.provenance` / `memory.intent`

- [ ] **Step 3: 登记标识与描述**

`PortImplementationIds.java`：新增 6 个 `public static final String` 常量（注释格式照既有风格：「心智状态 —— pgvector。」等），并在 `byPort()` 的 `Map` 里新增三个 entry：

```java
        Map.entry(MindStatePort.PORT_ID, List.of(MEMORY_MINDSTATE_PGVECTOR, MEMORY_MINDSTATE_IN_MEMORY)),
        Map.entry(ProvenancePort.PORT_ID, List.of(MEMORY_PROVENANCE_PGVECTOR, MEMORY_PROVENANCE_IN_MEMORY)),
        Map.entry(IntentReasoningPort.PORT_ID, List.of(MEMORY_INTENT_LLM, MEMORY_INTENT_FALLBACK)),
```

注意：`PortImplementationIds` 在 spec 层，依赖方向是 `spec ← spi ← core`，因此**可以**引用 `spi.mindstate` 的 `PORT_ID` 常量。

`PortImplementationCatalog.java`：
- `descriptors()` 中新增 6 条。pgvector 两条用 `normal(...)`，in-memory 与 fallback 两条用 `degraded(...)`。优先级沿用既有区间：正常实现 10–30，降级实现 900。
- `factories` 中新增 6 条工厂映射，键为实现标识。工厂参数从 `parameters` 取 JDBC 连接参数（复用既有 `longTermConnectionProvider(parameters)` 与 `PARAM_JDBC_URL` / `PARAM_JDBC_USERNAME` / `PARAM_JDBC_PASSWORD`），内存态与 fallback 实现不需要连接参数。

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=PortIdentifierConsistencyTest`
Expected: PASS —— 7 个测试全绿（新增端口的登记项此时已齐，但 `ContractVerificationCatalog` 尚未登记 → 第 3 个测试仍会失败，故本步**预期仍失败**，见 Step 5）

- [ ] **Step 5: 登记契约验证清单**

`ContractVerificationCatalog.java` 的 `VERIFIED` map 新增三条：

```java
            java.util.Map.entry("memory.mindstate", List.of(
                    InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                    PgVectorMindStateAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.provenance", List.of(
                    InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                    PgVectorProvenanceAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.intent", List.of(
                    LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                    FallbackIntentReasoningAdapter.IMPLEMENTATION_ID)),
```

- [ ] **Step 6: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=PortIdentifierConsistencyTest`
Expected: PASS —— 全部 7 个测试绿

- [ ] **Step 7: 提交**

```bash
git add agent-platform-spec agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/port/PortImplementationCatalog.java agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/port/ContractVerificationCatalog.java agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/port/PortIdentifierConsistencyTest.java
git commit -m "feat(port): register mind state, provenance and intent implementations"
```

---

### Task 2–4 合并执行说明

Task 2 的 `ContractVerificationCatalog` 登记引用 6 个实现类常量，这 6 个类由 Task 3（存储类实现）与 Task 4（意图类实现）创建。**因此 Task 2 必须在 Task 3、Task 4 之后执行**，否则编译不过。

**修正后的执行顺序**：Task 1 → Task 3 → Task 4 → Task 2 → Task 5 → …

Task 2 自身的步骤编号（Step 1–7）保持不变，只是执行位置后移。

---

### Task 3: 底座 · 心智状态与溯源实现（adapter 层）

**Files:**
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/pgvector/PgVectorMindStateAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/local/InMemoryMindStateAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/pgvector/PgVectorProvenanceAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/local/InMemoryProvenanceAdapter.java`
- Create: `agent-platform-adapter/src/main/resources/db/migration/V3__agent_platform_mind_state.sql`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/MindStateContract.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/ProvenanceContract.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/mindstate/MindStateContractTest.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/mindstate/PgVectorMindStatePersistenceTest.java`

**Interfaces:**
- Consumes: Task 1 的 `MindStatePort` / `ProvenancePort` / `MindStateRecord` / `MindStateDimension`；既有 `io.github.itaudio.agentplatform.spi.memory.ScopeResolver`、`io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect`（含 Task 之前已存在的 `upsertStatement(tableName, insertColumns, placeholders, conflictColumns, updateColumns)`）
- Produces:
  - `PgVectorMindStateAdapter implements MindStatePort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_MINDSTATE_PGVECTOR`、`PORT_ID = MindStatePort.PORT_ID`
  - `InMemoryMindStateAdapter implements MindStatePort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_MINDSTATE_IN_MEMORY`、`PORT_ID = MindStatePort.PORT_ID`
  - `PgVectorProvenanceAdapter implements ProvenancePort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_PROVENANCE_PGVECTOR`、`PORT_ID = ProvenancePort.PORT_ID`
  - `InMemoryProvenanceAdapter implements ProvenancePort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_PROVENANCE_IN_MEMORY`、`PORT_ID = ProvenancePort.PORT_ID`
  - `PgVectorMindStateAdapter` 构造签名：`PgVectorMindStateAdapter(VectorSqlDialect dialect, java.sql.Connection connectionProvider 不变，实际见下)` —— 见下方说明

**pgvector 适配器的连接获取方式**（必须与既有 `PgVectorSemanticMemoryAdapter` 完全一致）：复制该类的构造签名与连接获取逻辑，**不得**新造一套。`PgVectorSemanticMemoryAdapter` 提供三组构造（见其源码 `public PgVectorSemanticMemoryAdapter(` × 3），照抄其参数列表。

- [ ] **Step 1: 写失败测试 —— 契约断言套件**

`agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/MindStateContract.java`（照 `KnowledgeIndexerContract` 的形态：`public final class` + `static void verify(Fixture fixture)` + 每个断言一个 `public static void` 方法）：

```java
public final class MindStateContract {

    public static final String DIMENSION = MindStateDimension.EMOTION.label();
    public static final String VALUE = "近期焦虑";
    public static final String OTHER_VALUE = "情绪平稳";
    public static final String STATE_ID = "contract.state";
    public static final String OTHER_STATE_ID = "contract.other-state";

    public static void verify(Fixture fixture) {
        stateIsRetrievableByDimension(fixture);
        repeatedUpsertUpdatesInsteadOfDuplicating(fixture);
        archivedStateIsStillTraceable(fixture);
        correctedStateIsMarked(fixture);
        deleteRemovesAllStates(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
    }
    // ... 每个 public static void 断言方法体见 Step 3 的说明
}

public interface Fixture {
    MindStatePort populated();
    MindStatePort empty();
    List<MindStateRecord> allStatesOf(MindStatePort store);
}
```

各断言的语义（用 AssertJ）：

- `stateIsRetrievableByDimension`：写入一条 `DIMENSION` 状态 → `byDimension(DIMENSION)` 含该状态，且不含其它维度的状态。
- `repeatedUpsertUpdatesInsteadOfDuplicating`：同 `id` 写入两次不同 `value` → 活跃状态只有一条，取值是**第二次**的。
- `archivedStateIsStillTraceable`：`archive(id)` → `byDimension` 不含它，`archived(10)` 含它。
- `correctedStateIsMarked`：`correct(id, "user")` → `find(id)` 的 `corrected()` 为 `true`。
- `deleteRemovesAllStates`：写入两条 → `deleteAll()` 返回 `true` → `byDimension` 为空。
- `degradationStateIsDeclared`：实现声明的 `capability()` 中 `PortCapability.DEGRADED` 键存在且值为 `"true"` 或 `"false"`（**键必须存在**）。
- `degradedImplementationsMustNotDeclareVectorDimension`：若 `capability()` 的 `DEGRADED` 为 `"true"`，则 `VECTOR_DIMENSION` 键**不得**存在。

`ProvenanceContract.java` 同形态，断言：

- `linkIsQueryableFromBothSides`：`link(stateId, evidenceId)` → `evidenceIdsOf(stateId)` 含 evidenceId，`stateIdsOf(evidenceId)` 含 stateId。
- `unlinkRemovesDanglingReferences`：`unlink(evidenceId)` → 两向查询都不含该 evidenceId。
- `multipleEvidencePerState`：`link` 两条 → `evidenceIdsOf` 返回 2 条。

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-adapter -Dtest=MindStateContractTest`
Expected: 编译失败 —— 找不到 `MindStatePort` 实现类

- [ ] **Step 3: 实现内存态与 pgvector 适配器**

`InMemoryMindStateAdapter`：
- 内部 `Map<String, MindStateRecord> active` + `Map<String, MindStateRecord> archived` + `Map<String, String> fingerprintIndex`（语义指纹 → 状态 id）
- 幂等键：按 `dimension` + 归一化后的 `value` 计算指纹（归一化：去空白、转小写、折叠连续空白）→ 同指纹命中同一 `id`，走**更新**而非新增
- `upsert`：同 `id` 已存在 → 覆盖取值与 `confidence`，旧值移入 `archived`（**归档不删除**，对应「覆盖加归档」）；同指纹不同 `id` → 视为同一条，按指纹命中的那条更新
- `byDimension`：返回该维度全部活跃状态，按 `createdAt` **倒序**
- `capability()`：`Map.of(PortCapability.DEGRADED, "true")` —— **不得**声明 `VECTOR_DIMENSION`

`PgVectorMindStateAdapter`：
- 表 `agent_platform_mind_state`，字段：`id TEXT`、`tenant_id TEXT`、`owner_key TEXT`、`dimension TEXT`、`value TEXT`、`confidence DOUBLE PRECISION`、`created_at TIMESTAMPTZ`、`corrected BOOLEAN`、`fingerprint TEXT`
- 用 `VectorSqlDialect.upsertStatement(...)` 生成 upsert 语句（**必须用方言**，因为 H2 与 PostgreSQL 语法不同）
- 作用域过滤**由实现内部**注入的 `ScopeResolver` 取得并强制加在 WHERE 条件里
- `capability()`：`Map.of(PortCapability.DEGRADED, "false")`

`InMemoryProvenanceAdapter` / `PgVectorProvenanceAdapter`：表 `agent_platform_mind_state_provenance`，字段 `state_id TEXT`、`evidence_id TEXT`、`linked_at TIMESTAMPTZ`，主键 `(state_id, evidence_id)`。

`V3__agent_platform_mind_state.sql`：用 `CREATE TABLE IF NOT EXISTS` 语义写两张表，**不得**修改 `V1`/`V2` 的任何表。

- [ ] **Step 4: 写契约运行器并确认失败**

`MindStateContractTest.java`（照 `KnowledgeIndexerContractTest` 形态：`@TestInstance(Lifecycle.PER_CLASS)`、`@ParameterizedTest` + `@MethodSource("implementations")`、`@AfterAll` 里 `ContractVerificationRegistry.markVerified(portId, implId)`）：

```java
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                PgVectorMindStateAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.mindstate", implementationId);
        }
        for (String implementationId : List.of(
                InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                PgVectorProvenanceAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.provenance", implementationId);
        }
    }
```

`implementations()` 至少包含 `InMemoryMindStateAdapter` 与 `InMemoryProvenanceAdapter` 两条。

- [ ] **Step 5: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-adapter -Dtest=MindStateContractTest`
Expected: PASS

- [ ] **Step 6: 写 H2 持久化测试并确认失败**

`PgVectorMindStatePersistenceTest.java`：用 H2（PostgreSQL 兼容模式）连 `PgVectorMindStateAdapter` 跑**同一组** `MindStateContract.verify(...)` 断言 —— 照 `PgVectorIndexerPersistenceTest` 的形态。至少覆盖 `repeatedUpsertUpdatesInsteadOfDuplicating`（upsert 语义在 H2 上必须成立）与 `stateIsRetrievableByDimension`。

- [ ] **Step 7: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-adapter -Dtest=PgVectorMindStatePersistenceTest`
Expected: PASS

- [ ] **Step 8: 提交**

```bash
git add agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate agent-platform-adapter/src/main/resources/db/migration/V3__agent_platform_mind_state.sql agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/mindstate
git commit -m "feat(adapter): add mind state and provenance adapters with pgvector persistence"
```

---

### Task 4: 底座 · 意图推理实现（adapter 层）

**Files:**
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/intent/LlmIntentReasoningAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/intent/FallbackIntentReasoningAdapter.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/IntentReasoningContract.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/mindstate/IntentReasoningContractTest.java`

**Interfaces:**
- Consumes: Task 1 的 `IntentReasoningPort` / `ReasonedIntent` / `MindStateRecord`
- Produces:
  - `LlmIntentReasoningAdapter implements IntentReasoningPort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_INTENT_LLM`、`PORT_ID = IntentReasoningPort.PORT_ID`
  - `FallbackIntentReasoningAdapter implements IntentReasoningPort`：`IMPLEMENTATION_ID = PortImplementationIds.MEMORY_INTENT_FALLBACK`、`PORT_ID = IntentReasoningPort.PORT_ID`
  - `LlmIntentReasoningAdapter` 构造签名：`LlmIntentReasoningAdapter(ModelProviderPort modelProvider, String modelName)` —— 复用既有 `io.github.itaudio.agentplatform.spi.model.ModelProviderPort`（**不得**引入新的模型客户端类型）

- [ ] **Step 1: 写失败测试 —— 契约断言套件**

`IntentReasoningContract.java`：

```java
public final class IntentReasoningContract {

    public static final String CONTEXT = "用户说：哎，结束了。";
    public static final String PERSONA = "你是小暖，语气温柔";
    public static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    public static void verify(Fixture fixture) {
        intentIsStructured(fixture);
        intentCarriesBasisStateIds(fixture);
        futureStatesAreNotUsedAsBasis(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationStillProducesIntent(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        noStatesMeansNoIntent(fixture);
    }
}

public interface Fixture {
    IntentReasoningPort port();
    List<MindStateRecord> states();
}
```

各断言语义：

- `intentIsStructured`：`reason(...)` 返回的 `Optional` 有值；其 `intentSummary()` 非空白，`retrievalKeywords()` 非空。
- `intentCarriesBasisStateIds`：给定一条状态 → 返回的 `basisStateIds()` 含该状态 id。
- `futureStatesAreNotUsedAsBasis`：给一条 `createdAt` 在 `NOW` 之后的状态 → 其 id **不得**出现在 `basisStateIds()`。
- `degradationStateIsDeclared`：`capability()` 的 `DEGRADED` 键必须存在。
- `degradedImplementationStillProducesIntent`：对**降级**实现，`reason(...)` 返回的意图**不得**为空 `Optional`，且 `intentSummary()` 非空白、`retrievalKeywords()` 非空、`basisStateIds()` **非空** —— 这三条正是「降级不产出空意图」「降级不产出无依据意图」的守卫。
- `degradedImplementationsMustNotDeclareVectorDimension`：降级实现不得声明 `VECTOR_DIMENSION`。
- `noStatesMeansNoIntent`：`accessibleStates` 为空时 → `reason(...)` 返回 `Optional.empty()`（**不是**返回无依据的意图）。

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-adapter -Dtest=IntentReasoningContractTest`
Expected: 编译失败 —— 找不到实现类

- [ ] **Step 3: 实现两个适配器**

`FallbackIntentReasoningAdapter`（降级）：
- **不得**产出空意图。策略：从 `currentContext` 抽取关键词（按空白与标点切分，取长度 ≥ 2 的词，最多 8 个）作为 `retrievalKeywords`；`intentSummary` 取一句固定模板拼接上下文摘要（如 `"需要围绕当前话题回忆相关经历"`）；`basisStateIds` 取 `accessibleStates` 中**时间不晚于 `now`** 的状态的 id（最多 3 个，按 `createdAt` 倒序）
- **无可用状态时返回 `Optional.empty()`** —— 这是「没有意图」，不是「无依据的意图」
- `degraded` 标志置 `true`
- `capability()`：`Map.of(PortCapability.DEGRADED, "true")`，**不得**声明 `VECTOR_DIMENSION`

`LlmIntentReasoningAdapter`（正常）：
- 经 `ModelProviderPort` 发起一次推理，请求**结构化输出**（JSON），解析出 `intentSummary` / `retrievalKeywords` / `basisStateIds`
- 解析失败或模型不可用 → **不得**抛异常中断调用；改为**委托** `FallbackIntentReasoningAdapter` 产出降级意图，并在返回的 `ReasonedIntent` 上标记 `degraded = true`
- 传给模型的 `accessibleStates` **必须先过滤掉 `createdAt` 晚于 `now` 的状态**（时间截断在**调用模型之前**做，不依赖模型自觉）
- 过滤后**无可用状态** → 直接返回 `Optional.empty()`（不调模型）
- `capability()`：`Map.of(PortCapability.DEGRADED, "false")`

- [ ] **Step 4: 写契约运行器并确认失败**

`IntentReasoningContractTest.java`（照 `KnowledgeIndexerContractTest` 形态）：`implementations()` 至少包含 `LlmIntentReasoningAdapter`（用一个返回固定结构的假 `ModelProviderPort`）与 `FallbackIntentReasoningAdapter` 两条；`@AfterAll` 登记：

```java
        for (String implementationId : List.of(
                LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                FallbackIntentReasoningAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.intent", implementationId);
        }
```

- [ ] **Step 5: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-adapter -Dtest=IntentReasoningContractTest`
Expected: PASS

- [ ] **Step 6: 提交**

```bash
git add agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/mindstate/intent agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/IntentReasoningContract.java agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/mindstate/IntentReasoningContractTest.java
git commit -m "feat(adapter): add intent reasoning adapters with degraded fallback"
```

---

### Task 5: 底座 · 心智状态能力装配

**Files:**
- Create: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/mindstate/MindStateCapability.java`
- Create: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/mindstate/MindStateRegistry.java`
- Modify: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/ImplementedCapabilities.java`
- Modify: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/DefaultCapabilityWiring.java`
- Modify: `agent-platform-spec/src/main/java/io/github/itaudio/agentplatform/spec/CapabilityConfigSchema.java`
- Test: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/capability/mindstate/MindStateCapabilityTest.java`

**Interfaces:**
- Consumes: Task 1 的 `MindStatePort` / `MindStateRecord`；Task 3 的适配器；既有 `io.github.itaudio.agentplatform.spi.capability.AgentCapability`、`ConfigKeyAwareCapability`、`CapabilityContext`
- Produces:
  - `MindStateCapability.CAPABILITY_ID = "memory.mindstate"`
  - `MindStateCapability` 公开读写入口：`MindStateRecord remember(MindStateRecord record)`、`List<MindStateRecord> statesOf(String dimension)`、`Optional<MindStateRecord> find(String id)`、`boolean correct(String id, String correctedBy)`、`boolean deleteAll()`
  - `MindStateRegistry`：`register(String implementationId, MindStatePort port)`、`resolve(String implementationId)`、`find(String implementationId)`、`registeredImplementationIds()`

- [ ] **Step 1: 写失败测试**

`MindStateCapabilityTest.java`：

```java
@Test
@DisplayName("能力 未声明时不产生任何存储与读写行为")
void undeclaredCapabilityHasNoBehavior() {
    MindStateCapability capability = new MindStateCapability(new MindStateRegistry());
    assertThatThrownBy(() -> capability.remember(record()))
            .isInstanceOf(IllegalStateException.class);
}

@Test
@DisplayName("能力 装配后读写走注册表")
void declaredCapabilityReadsThroughRegistry() {
    MindStateRegistry registry = new MindStateRegistry();
    registry.register("memory.mindstate.in-memory", new InMemoryMindStateAdapter(scopeResolver));
    MindStateCapability capability = new MindStateCapability(registry);
    capability.onAssemblyStart();
    // 断言 remember 返回的记录 id 与写入一致
}
```

**失败路径必须覆盖**：能力未声明时 `remember` 抛 `IllegalStateException`（对应既有 `LongTermMemoryCapability` 的「未声明即不可用」口径）。

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=MindStateCapabilityTest`
Expected: 编译失败 —— 找不到 `MindStateCapability`

- [ ] **Step 3: 实现能力与注册表**

`MindStateCapability` 照 `LongTermMemoryCapability` 的形态写：
- `CAPABILITY_ID = "memory.mindstate"`
- `EFFECTIVE_CONFIG_KEYS` 常量声明本能力生效的配置键（见 Step 4）
- 持有 `MindStateRegistry`；装配期由 `apply(...)` 解析配置的存储实现标识并在注册表里 `find`，找不到 → **装配期失败**并指明存储不可用（SHALL NOT 静默回退默认存储）
- `onAssemblyStart()` 按装配周期重置「已启用」门禁
- 未声明时不产生任何存储与读写行为

`MindStateRegistry` 照 `LongTermStoreRegistry` 形态写（`register` / `resolve` / `find` / `registeredImplementationIds`）。

- [ ] **Step 4: 登记能力清单与配置 schema**

`ImplementedCapabilities.java` 的 `IMPLEMENTED` 列表追加 `MindStateCapability.class`（**必须**追加 —— 否则 `ConfigKeyEffectivenessGuardTest` 会把本能力的键归入「未实现」通道而逃过守护）。

`CapabilityConfigSchema.java` 的 `SCHEMA` 追加：

```java
            Map.entry("memory.mindstate", List.of(
                    new ConfigKey("store", "...", ...),
                    ...)),
```

`ConfigKey` 的构造签名与字段**照既有条目逐字对齐**（读 `SCHEMA` 里 `memory.longterm` 那条的写法照抄）。至少两个键：`store`（存储实现标识）与 `enabled`（启用开关）。

`DefaultCapabilityWiring.java`：
- `DEFAULT_CAPABILITY_IDS` 集合**追加** `MindStateCapability.CAPABILITY_ID`
- `buildCapabilities(...)` 中构造并 `capabilities.put(MindStateCapability.CAPABILITY_ID, ...)`
- 若需要能力侧落点（如注册表），在 `CapabilitySideTargets` 增加 `register(MindStateRegistry)` 并在此登记

- [ ] **Step 5: 跑测试确认通过**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=MindStateCapabilityTest`
Expected: PASS

- [ ] **Step 6: 跑既有守护测试确认未回退**

Run: `mvn -B test -o -pl agent-platform-core`
Expected: PASS —— 全部绿，含 `ConfigKeyEffectivenessGuardTest`、`ImplementedCapabilities` 相关守护、`AssemblyDeterminismAndIdempotencyTest`（若在 core 模块）

- [ ] **Step 7: 提交**

```bash
git add agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/mindstate agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/ImplementedCapabilities.java agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/DefaultCapabilityWiring.java agent-platform-spec/src/main/java/io/github/itaudio/agentplatform/spec/CapabilityConfigSchema.java agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/capability/mindstate
git commit -m "feat(core): wire mind state capability into assembly"
```

---

### Task 6: 底座 · 契约对齐文档与一致性守护

**Files:**
- Create: `docs/contracts/mind-state-contract.md`
- Create: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/contract/MindStateContractAlignmentTest.java`
- Create: `docs/GLOSSARY.md`
- Create: `docs/adr/ADR-0011-mind-state-ports.md`

**Interfaces:**
- Consumes: Task 1 的契约形态；Task 3/4 的实现形态
- Produces: 契约对齐文档的**机器可解析片段** —— 测试据此断言应用侧形态一致

- [ ] **Step 1: 写契约对齐文档**

`docs/contracts/mind-state-contract.md` 必须包含一段 **fenced JSON 代码块**，标记为 `json` 且带标题 `contract-shape`：

```json
{
  "mindStateRecordFields": ["id", "tenantId", "ownerKey", "dimension", "value", "confidence", "createdAt", "corrected"],
  "dimensions": ["emotion", "relationship", "preference", "turning_point", "trust"],
  "intentFields": ["intentSummary", "retrievalKeywords", "basisStateIds", "degraded"],
  "portIds": ["memory.mindstate", "memory.provenance", "memory.intent"],
  "confidenceRange": [0.0, 1.0],
  "provenanceBidirectional": true,
  "timeTruncationRequired": true,
  "intentBasisRequired": true,
  "intentReasoningReturnsOptional": true
}
```

文档正文说明每个字段的语义、必填约束、作用域口径、时间截断要求、降级语义。

**必须显式记录的两处平台侧形态差异**（应用侧照此对齐）：
1. **`createdAt` 类型** —— 底座用 `java.time.Instant`，应用侧沿用既有 `MemoryRecord` 的毫秒 `long`；两者语义等价（UTC 毫秒），**字段名与顺序逐字一致**。一致性测试只断言**字段名与顺序**，不断言类型。
2. **`MindStateRecord` 无 `scope()` 访问器** —— 与兄弟 `MemoryRecord.scope()` 形态不一致。底座契约模块不得依赖 `spi.memory`（`MemoryScope`），故不提供该访问器；**平台侧消费方直接读 `tenantId` / `ownerKey` 两个字段**。应用侧若提供 `scope()` 便利方法，不构成形态偏离（字段集仍是判据）。

- [ ] **Step 2: 写失败测试**

`MindStateContractAlignmentTest.java`：
- 读取 `docs/contracts/mind-state-contract.md`，抽取标题为 `contract-shape` 的 JSON 块
- 断言 JSON 的 `mindStateRecordFields` 与 `MindStateRecord` 的 record component 名单**逐项一致**（用 `java.lang.reflect` 取 `MindStateRecord.class.getRecordComponents()`）
- 断言 JSON 的 `portIds` 与三个 `PORT_ID` 常量一致
- 断言 JSON 的 `dimensions` 与 `MindStateDimension` 各成员的 `label()` 一致
- 断言 JSON 的 `intentFields` 与 `ReasonedIntent` 的 record component 名单一致

**注意**：该测试读取的是**文档**，不是应用侧代码 —— 它守住「文档 = 底座契约」这一侧；应用侧那一侧由 Task 12 的测试守住。两边合起来构成双向校验。

- [ ] **Step 3: 跑测试确认失败**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=MindStateContractAlignmentTest`
Expected: FAIL —— 文档不存在或 JSON 块解析失败

- [ ] **Step 4: 写文档使测试通过**

Run: `mvn -B test -o -pl agent-platform-core -Dtest=MindStateContractAlignmentTest`
Expected: PASS

- [ ] **Step 5: 写术语表与 ADR**

`docs/GLOSSARY.md`：定义并区分 **情景证据**（原始事件，客观，不可变）/ **心智状态**（推断判断，可错可纠正，按维度组织，带置信度）/ **外部知识**（世界事实，只读，来自知识库）。三者不可混用。

`docs/adr/ADR-0011-mind-state-ports.md`：照 `docs/adr/ADR-0010-xinchuang-abstract-only.md` 的格式（选项 / 选定 / 理由 / 未选原因 / 代价 / 关联变更），记录：
- 选项 A：心智状态作为独立第五层端口（选定）
- 选项 B：塞进既有 `memory.semantic` 端口 —— 未选理由：语义记忆存取的是**事实**，心智状态存取的是**推断**，契约语义不同
- 选项 C：塞进 `knowledge.retriever` —— 未选理由：知识库是只读事实源，混入推断会污染事实
- 代价：多一个端口与一组实现，装配期需校验；心智状态与知识库的边界需靠测试守住
- 关联变更：`add-bionic-memory-mind-state`

- [ ] **Step 6: 提交**

```bash
git add docs/contracts/mind-state-contract.md docs/GLOSSARY.md docs/adr/ADR-0011-mind-state-ports.md agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/contract
git commit -m "docs(platform): add mind state contract alignment doc, glossary and ADR"
```

---

### Task 7: 底座 · 已知限制登记

**Files:**
- Modify: `docs/known-limitations.md`

**Interfaces:**
- Consumes: 无
- Produces: 两条登记条目（供文档一致性门禁校验）

- [ ] **Step 1: 写两条登记条目**

在 `docs/known-limitations.md` 追加两条，格式与既有条目一致（结论 / 为什么 / 影响）：

1. **「本期不做专用小模型训练」** —— 结论：意图推理当前使用通用大模型；为什么：专用小模型需 SFT/RL 训练管线与 GPU，本期不具备；影响：情境化运用效果达不到论文报告的 59.0%，需用消融监控持续观测退化；缓解：意图推理端口已为专用小模型留出实现位，训练作为独立后续变更。
2. **「两套记忆契约并存」** —— 结论：`voice-companion` 与 `agent-platform` 各有一套记忆契约，本期未统一；为什么：平台构件未发布到公共仓库，跨仓库依赖在 clone 场景下不可解析；影响：心智状态契约需在两边各写一份实现，字段一致性靠契约对齐文档 + 双向测试守住；收敛路径：待平台构件发布后，作为独立变更执行。

- [ ] **Step 2: 跑文档一致性门禁**

Run: `mvn -B test -o -pl agent-platform-core`（含交付文档一致性守护的模块）
Expected: PASS

- [ ] **Step 3: 提交**

```bash
git add docs/known-limitations.md
git commit -m "docs(platform): record mind state boundaries in known limitations"
```

---

### Task 8: 应用 · 契约对齐实现（心智状态存储 + 溯源）

**Files:**
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateEntry.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateDimension.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateStore.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/ScopedMindStateStore.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/ProvenanceStore.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/ScopedProvenanceStore.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/MindStateStoreTest.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/MindStateContractAlignmentTest.java`

**Interfaces:**
- Consumes: 底座 `docs/contracts/mind-state-contract.md`（**跨仓读取**：应用侧测试直接读该文档的路径 `D:\myproject\.worktrees\agent-platform-mindstate\docs\contracts\mind-state-contract.md`，或读应用侧自己复制的 `docs/contracts/mind-state-contract.md` —— **选后者**，应用侧仓库也放一份**内容逐字相同**的副本，由 Task 14 的一致性校验确保两份不漂移）
- Produces:
  - `MindStateEntry` record，字段与底座 `MindStateRecord` **逐项同名同序**：`String id, String tenantId, String ownerKey, String dimension, String value, double confidence, long createdAt, boolean corrected`
    - **注意**：底座用 `Instant createdAt`，应用侧既有 `MemoryRecord` 用 `long createdAt` —— 应用侧沿用 `long`（毫秒），**对齐文档必须记录这一点**（Task 14 校验的是**字段名与顺序**，时间类型差异在文档中显式声明）
  - `MindStateDimension` 枚举，成员与底座一一对应：`EMOTION("emotion")`、`RELATIONSHIP("relationship")`、`PREFERENCE("preference")`、`TURNING_POINT("turning_point")`、`TRUST("trust")`
  - `MindStateStore` 接口：`MindStateEntry upsert(MindStateEntry entry)`、`List<MindStateEntry> byDimension(String dimension)`、`Optional<MindStateEntry> find(String id)`、`List<MindStateEntry> archived(int topK)`、`boolean archive(String id)`、`boolean correct(String id, String correctedBy)`、`boolean deleteAll()`
  - `ScopedMindStateStore` 构造：`ScopedMindStateStore(MindStateStore delegate, ScopeResolver scopeResolver)`
  - `ProvenanceStore` 接口：`void link(String stateId, String evidenceId)`、`void unlink(String evidenceId)`、`List<String> evidenceIdsOf(String stateId)`、`List<String> stateIdsOf(String evidenceId)`
  - `ScopedProvenanceStore` 构造：`ScopedProvenanceStore(ProvenanceStore delegate, ScopeResolver scopeResolver)`

**对齐文档的时间类型差异**：在应用侧的 `docs/contracts/mind-state-contract.md` 副本中，`createdAt` 字段的类型标注为 `long`（毫秒时间戳），并加一行说明「底座为 `Instant`，应用侧为毫秒 `long`；两者语义等价（UTC 毫秒），字段名与顺序逐字一致」。

- [ ] **Step 1: 写失败测试**

`MindStateStoreTest.java`：
- `upsertBySameDimensionValueUpdatesInsteadOfDuplicating`：同维度同值的两次写入 → 只一条活跃记录，取值为第二次
- `archivedStateRemainsTraceable`：`archive` → `byDimension` 不含、`archived` 含
- `correctMarksTheEntry`：`correct` → `corrected()` 为 `true`
- `deleteAllRemovesEverything`：`deleteAll` → `byDimension` 空
- `scopeIsEnforcedWithoutCallerParameter`：切换 `ScopeResolver` 到另一个主体 → 读不到前一主体的记录（**失败路径**）

- [ ] **Step 2: 跑测试确认失败**

Run（在 `D:\myproject\.worktrees\voice-companion-mindstate\core\cloud`）：`mvn -B test -o -Dtest=MindStateStoreTest`
Expected: 编译失败 —— 找不到 `MindStateStore`

- [ ] **Step 3: 实现存储**

`ScopedMindStateStore`：**作用域过滤由它强制施加**（照 `ScopedJsonStore` / `ScopedCompanionMemoryStore` 的既有口径 —— 作用域**不作为方法入参**，由 `ScopeResolver` 取得）。它把 `tenantId`/`ownerKey` 写进/读出记录，并对 `byDimension` / `find` / `archived` 的结果按当前作用域过滤。

幂等键：复用**既有** `com.company.bj.voice.cloud.memory.companion.SemanticFingerprint.of(String)` 与 `equivalent(left, right)` —— 语义等价的表述命中同一键。**不得**新造一套归一化算法。

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=MindStateStoreTest`
Expected: PASS

- [ ] **Step 5: 写契约对齐自测**

`MindStateContractAlignmentTest.java`：
- 读应用侧 `docs/contracts/mind-state-contract.md`（仓库内相对路径）
- 抽取 `contract-shape` JSON 块
- 断言 `mindStateRecordFields` 与 `MindStateEntry.class.getRecordComponents()` 的**名字与顺序**逐项一致
- 断言 `dimensions` 与 `MindStateDimension` 各成员的 `label()` 一致
- 断言 `portIds` 包含三个端口标识
- 断言 `intentFields` 与应用侧意图类的 record component 名单一致（意图类在 Task 9 创建 —— 本步骤先留待 Task 9 后补齐，或本测试只断言前三项）

- [ ] **Step 6: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=MindStateContractAlignmentTest`
Expected: PASS

- [ ] **Step 7: 提交**

```bash
git add core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate docs/contracts/mind-state-contract.md
git commit -m "feat(voice): add mind state and provenance stores aligned to platform contract"
```

---

### Task 9: 应用 · 意图推理器实现

**Files:**
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent/ReasonedIntent.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent/IntentReasoner.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent/LlmIntentReasoner.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent/FallbackIntentReasoner.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/intent/IntentReasonerTest.java`

**Interfaces:**
- Consumes: Task 8 的 `MindStateEntry`；既有 `com.company.bj.voice.cloud.reply.ReplyPhrasing`（**不适用** —— 它是措辞端口，语义不同，**不得**复用）；既有 `com.company.bj.voice.cloud.agent.EmpathySubAgent` 的模型调用形态（参照其 HTTP 客户端写法，**不得**引入新客户端类型）
- Produces:
  - `ReasonedIntent` record：`String intentSummary, List<String> retrievalKeywords, List<String> basisStateIds, boolean degraded` —— 与底座**字段名与顺序逐字一致**；**空 `basisStateIds` 抛 `IllegalArgumentException`**（无依据的意图不可表示）
  - `IntentReasoner` 接口：`Optional<ReasonedIntent> reason(String currentContext, String persona, List<MindStateEntry> accessibleStates, long nowMillis)` —— 返回 `Optional`（与底座 `IntentReasoningPort` 同形）：无可用状态时返回 `Optional.empty()`
  - `FallbackIntentReasoner` 无参构造
  - `LlmIntentReasoner` 构造：`LlmIntentReasoner(java.util.function.Function<String, String> modelInvoker, String modelName)`，其中 `modelInvoker` 接收构造好的提示词、返回模型原始输出文本 —— **这样可测且不绑死客户端形态**

**设计说明**：应用侧**不引入**新的模型客户端类型。用函数式入参（`Function<String, String>`）承载模型调用，由 `CloudBeansConfig` 在装配期注入真实实现 —— 与既有 `ReplyPhrasing` 的「模板 / 大模型」二选一形态同构。

- [ ] **Step 1: 写失败测试**

`IntentReasonerTest.java`：
- `fallbackProducesStructuredIntent`：`FallbackIntentReasoner` 产出非空 `intentSummary` 与非空 `retrievalKeywords`，`degraded()` 为 `true`，且 `basisStateIds()` **非空**
- `basisStateIdsExcludeFutureStates`：传入 `createdAt` 晚于 `nowMillis` 的状态 → 其 id 不在 `basisStateIds()`
- `noStatesMeansNoIntent`：`accessibleStates` 为空 → 返回 `Optional.empty()`（**不是**无依据的意图）
- `llmReasonerFallsBackWhenModelFails`：`modelInvoker` 抛异常 → `LlmIntentReasoner` **不抛异常**，返回 `degraded()` 为 `true` 且 `intentSummary()` 非空的意图
- `llmReasonerParsesStructuredOutput`：`modelInvoker` 返回合法 JSON → 解析出 `intentSummary` / `retrievalKeywords` / `basisStateIds`
- `llmReasonerRejectsNonStructuredOutput`：`modelInvoker` 返回散文 → **不**把散文当 `intentSummary` 直接透传（降级为 fallback 的结构化意图），`retrievalKeywords()` 仍非空
- `reasonedIntentRejectsEmptyBasis`：`new ReasonedIntent("s", List.of("k"), List.of(), false)` → 抛 `IllegalArgumentException`

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -Dtest=IntentReasonerTest`
Expected: 编译失败 —— 找不到 `IntentReasoner`

- [ ] **Step 3: 实现两个推理器**

`FallbackIntentReasoner`：
- `retrievalKeywords`：从 `currentContext` 按空白与标点切分，取长度 ≥ 2 的词，最多 8 个
- `intentSummary`：固定模板 + 上下文摘要（截断到 40 字）
- `basisStateIds`：`accessibleStates` 中 `createdAt <= nowMillis` 的条目 id，最多 3 个，按 `createdAt` 倒序
- `degraded` = `true`
- **过滤后无可用状态 → 返回 `Optional.empty()`**

`LlmIntentReasoner`：
- **先做时间截断**（过滤 `createdAt > nowMillis` 的状态），**再**构造提示词调用 `modelInvoker`
- **过滤后无可用状态 → 返回 `Optional.empty()`**（不调模型）
- 解析模型输出为 JSON；解析失败 → 委托 `FallbackIntentReasoner`
- `modelInvoker` 抛异常 → 委托 `FallbackIntentReasoner`（**不得**向上抛）
- 解析成功 → `degraded` = `false`

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=IntentReasonerTest`
Expected: PASS

- [ ] **Step 5: 补齐 Task 8 的对齐自测断言**

在 `MindStateContractAlignmentTest` 中补上 `intentFields` 与 `ReasonedIntent.class.getRecordComponents()` 名单一致的断言。

Run: `mvn -B test -o -Dtest=MindStateContractAlignmentTest`
Expected: PASS

- [ ] **Step 6: 提交**

```bash
git add core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent core/cloud/src/test/java/com/company/bj/voice/cloud/memory/intent core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate
git commit -m "feat(voice): add intent reasoners with structured fallback"
```

---

### Task 10: 应用 · 意图驱动召回改造

**Files:**
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent/IntentDrivenRecallService.java`
- Modify: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/companion/SessionMemoryOrchestrator.java`
- Modify: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/companion/RecallFusion.java`（**仅新增**方法，不改既有方法）
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/intent/IntentDrivenRecallServiceTest.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/companion/IntentAwareOrchestratorTest.java`

**Interfaces:**
- Consumes: Task 9 的 `ReasonedIntent` / `IntentReasoner`；既有 `SessionMemoryOrchestrator` / `RecallFusion` / `ParallelRecallService`
- Produces:
  - `SessionMemoryOrchestrator` **新增**（不改既有）方法：`List<ScoredMemoryRecord> recallByIntent(String sessionId, ReasonedIntent intent, int limit)`
  - `RecallFusion` **新增**方法：`List<ScoredMemoryRecord> fuseWithIntent(List<List<ScoredMemoryRecord>> routes, ReasonedIntent intent)`
  - `IntentDrivenRecallService` 构造：`IntentDrivenRecallService(IntentReasoner reasoner, SessionMemoryOrchestrator orchestrator, RecallFusion fusion)`
  - `IntentDrivenRecallService` 方法：`RecallOutcome recall(String sessionId, String userText, int limit)`
  - `RecallOutcome` record：`List<ScoredMemoryRecord> memories, List<String> evidenceCitations, ReasonedIntent intent, boolean fallbackToUserText`

- [ ] **Step 1: 写失败测试**

`IntentDrivenRecallServiceTest.java`：
- `recallUsesIntentKeywordsNotUserText`：意图的 `retrievalKeywords` 与用户原话**不同** → 断言召回路径使用了意图关键词（用一个假 orchestrator 记录收到的查询串）
- `fallbackIsRecordedWhenIntentUnavailable`：`IntentReasoner` 返回 `Optional.empty()`（无意图）→ `RecallOutcome.fallbackToUserText()` 为 `true`，**且**回退事实被记录（断言有一个可查询的降级计数或标记）
- `degradedIntentAlsoFallsBackAndRecords`：`IntentReasoner` 返回 `degraded=true` 且关键词为空的意图 → 同样回退且记录
- `candidatesCarryIntentAndStateBasis`：召回结果中每条候选可回溯到意图标识与状态标识
- `evidenceAndStateAreDistinguishable`：结果中原始证据条目与心智状态条目可区分（用不同的标记接口判定）

`IntentAwareOrchestratorTest.java`：
- `existingRecallSignatureStillWorks`：既有 `recall(sessionId, query, limit)` 行为**逐字不变**（写入一条记忆 → 按原话能召回）
- `existingRecallIsNotSilentlyChanged`：既有 `recall` 在意图可用时**仍然**按原话检索（本期不改既有路径语义，只新增入口）—— 这条锁住「不静默改变既有行为」

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -Dtest=IntentDrivenRecallServiceTest,IntentAwareOrchestratorTest`
Expected: 编译失败 —— 找不到 `IntentDrivenRecallService`

- [ ] **Step 3: 实现意图驱动召回**

`SessionMemoryOrchestrator.recallByIntent(String sessionId, ReasonedIntent intent, int limit)`：
- 以 `intent.retrievalKeywords()` 构造查询（多关键词时逐个查后合并去重）
- 复用既有 `store.searchScored(...)` 与 `RecallFusion` 的衰减/重要度逻辑
- 返回的 `ScoredMemoryRecord` **附加**意图标识与依据状态标识（通过 `ScoredMemoryRecord` 的新增可选字段或新增包装类型 —— 选**新增包装类型** `IntentAwareMemoryRecord`，避免改既有 `ScoredMemoryRecord` 签名）

`RecallFusion.fuseWithIntent(...)`：在既有 RRF 融合之上，把意图依据状态标识匹配的候选**提权**（乘性因子，与既有「衰减与重要度为乘性因子」的口径一致），不改变既有 `fuse` 方法。

`IntentDrivenRecallService.recall(...)`：
- 调用 `reasoner.reason(...)` 得到 `Optional<ReasonedIntent>`
- **`Optional.empty()`**（无意图）或意图 `degraded` 且关键词为空 → 走既有 `orchestrator.recall(sessionId, userText, limit)`，**并**把 `fallbackToUserText` 置 `true` + **记录降级事实**（用既有日志/指标通道；若无现成指标通道，用一个 `AtomicLong` 计数器 + 日志，**不得**静默）
- 否则走 `orchestrator.recallByIntent(...)`

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=IntentDrivenRecallServiceTest,IntentAwareOrchestratorTest`
Expected: PASS

- [ ] **Step 5: 跑既有门禁确认未回退**

Run: `mvn -B test -o`
Expected: PASS —— 全部绿，含 `MemoryRecallScorer` / `MemoryAnswerScorer` 相关测试

- [ ] **Step 6: 提交**

```bash
git add core/cloud/src/main/java/com/company/bj/voice/cloud/memory/intent core/cloud/src/main/java/com/company/bj/voice/cloud/memory/companion/SessionMemoryOrchestrator.java core/cloud/src/main/java/com/company/bj/voice/cloud/memory/companion/RecallFusion.java core/cloud/src/test/java/com/company/bj/voice/cloud/memory
git commit -m "feat(voice): drive recall by reasoned intent while keeping existing recall path intact"
```

---

### Task 11: 应用 · 离线状态提炼与四道治理闸

**Files:**
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateExtractor.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateConsolidationService.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateGuard.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/MindStateGuardChain.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/TimeCutoffGuard.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/RoleVisibilityGuard.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/IdentitySeparationGuard.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate/CorrectionEntryPoint.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/MindStateGuardTest.java`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/MindStateConsolidationServiceTest.java`

**Interfaces:**
- Consumes: Task 8 的 `MindStateStore` / `MindStateEntry` / `ProvenanceStore`；Task 9 的 `IntentReasoner`
- Produces:
  - `MindStateGuard` 接口：`MindStateEntry admit(MindStateEntry entry)` —— 返回 `null` 表示拒绝
  - `MindStateGuardChain` 构造：`MindStateGuardChain(List<MindStateGuard> guards)`，方法 `MindStateEntry admit(MindStateEntry entry)`
  - `TimeCutoffGuard` 构造：`TimeCutoffGuard(LongSupplier nowSupplier)` —— 拒绝 `createdAt` 晚于当前时刻的条目
  - `RoleVisibilityGuard` 构造：`RoleVisibilityGuard(Set<String> visibleDimensions)` —— 不在可见维度集合内的条目被拒绝
  - `IdentitySeparationGuard` 构造：`IdentitySeparationGuard(Set<String> userFacts, Set<String> personaFacts)` —— 出现在 `userFacts` 中的内容**不得**被标记为角色扮演信息，反之亦然
  - `MindStateExtractor` 构造：`MindStateExtractor(IntentReasoner reasoner, MindStateStore store, ProvenanceStore provenance)`，方法 `ExtractionOutcome extract(String conversationText, String evidenceId)`
  - `ExtractionOutcome` record：`int statesExtracted, int statesRejected, boolean degraded`
  - `MindStateConsolidationService` 构造：`MindStateConsolidationService(MindStateStore store, ProvenanceStore provenance, MindStateGuardChain guards)`，方法 `ConsolidationOutcome consolidate(String conversationText, String evidenceId)`
  - `CorrectionEntryPoint` 方法：`boolean correct(String stateId, String correctedBy)`、`boolean deleteAll()`

- [ ] **Step 1: 写失败测试**

`MindStateGuardTest.java`（每道闸各一条 + 失败路径）：
- `timeCutoffRejectsFutureState`：`createdAt` 晚于当前的条目 → `admit` 返回 `null`
- `roleVisibilityRejectsInvisibleDimension`：维度不在可见集合 → `null`
- `identitySeparationRejectsMixedAttribution`：内容同时属于用户事实与角色扮演 → `null`
- `chainAppliesAllGuards`：`MindStateGuardChain` 依次施加 → 任一拒绝即拒绝
- `correctionEntryPointMarksAndDeletes`：`correct` 后 `corrected()` 为 `true`；`deleteAll` 后无残留

`MindStateConsolidationServiceTest.java`：
- `extractionWritesStatesAndLinksProvenance`：提炼后状态写入存储，且 `evidenceIdsOf(stateId)` 含 `evidenceId`
- `extractionDoesNotWriteToEpisodicEvidence`：提炼**只**写心智状态，不写情景证据（断言情景存储的记录数不变）
- `extractionIsIdempotent`：同一 `evidenceId` 重复提炼 → 不产生重复状态（命中同一指纹）
- `extractionFailureDoesNotThrow`：推理器抛异常 → 捕获并记日志，返回 `degraded` 结果，**不**向上抛

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -Dtest=MindStateGuardTest,MindStateConsolidationServiceTest`
Expected: 编译失败 —— 找不到实现类

- [ ] **Step 3: 实现闸与提炼**

四道闸各自成类，实现 `MindStateGuard.admit`。`MindStateGuardChain` 按构造顺序依次施加，**任一**返回 `null` 即整体拒绝。

`MindStateConsolidationService.consolidate(...)`：
1. 调 `extractor.extract(conversationText, evidenceId)` 得到候选状态
2. 逐条过 `guards.admit(...)`，被拒的**丢弃且计数**（不写入）
3. 通过的写入 `store`，并 `provenance.link(stateId, evidenceId)`
4. 返回 `ConsolidationOutcome`

**异步**：`consolidate` 必须在**会话响应已下发之后**执行。既有 `MemoryUpdateService` 的异步抽取形态可参照 —— 复用既有异步机制（**不得**阻塞主链路）。

- [ ] **Step 4: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=MindStateGuardTest,MindStateConsolidationServiceTest`
Expected: PASS

- [ ] **Step 5: 跑全量确认未回退**

Run: `mvn -B test -o`
Expected: PASS

- [ ] **Step 6: 提交**

```bash
git add core/cloud/src/main/java/com/company/bj/voice/cloud/memory/mindstate core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate
git commit -m "feat(voice): add mind state extraction and four governance guards"
```

---

### Task 12: 应用 · 评测门禁扩展（消融监控）

**Files:**
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/eval/MindStateScorer.java`
- Create: `core/cloud/src/main/java/com/company/bj/voice/cloud/eval/MindStateAblationScorer.java`
- Create: `core/eval/mind_state-eval.txt`（评测集，格式照 `core/eval/memory_recall-eval.txt`）
- Create: `core/eval/mind_state_ablation-eval.txt`
- Test: `core/cloud/src/test/java/com/company/bj/voice/cloud/eval/MindStateScorerTest.java`

**Interfaces:**
- Consumes: Task 10 的 `IntentDrivenRecallService`；既有 `com.company.bj.voice.cloud.eval.EvalExecutor.Scorer` 与 `MemoryRecallScorer` 的两阶段形态
- Produces:
  - `MindStateScorer implements EvalExecutor.Scorer`：`ScoreResult score(EvalDataset dataset)` —— 照 `MemoryRecallScorer` 的签名（读 `MemoryRecallScorer` 源码确认 `EvalExecutor.Scorer` 的确切方法签名）
  - `MindStateAblationScorer implements EvalExecutor.Scorer`：度量「去掉意图推理」与「完整方法」的差值

- [ ] **Step 1: 读既有打分器签名**

Read: `core/cloud/src/main/java/com/company/bj/voice/cloud/eval/MemoryRecallScorer.java` 与 `EvalExecutor.java`
确认 `EvalExecutor.Scorer` 的方法签名、`ScoreResult` 的字段、`EvalDataset` 的结构。

- [ ] **Step 2: 写失败测试**

`MindStateScorerTest.java`：
- `scorerProducesReproducibleResult`：同一评测集跑两次 → 结果**逐项相等**（可复现）
- `ablationShowsIntentReasoningIsLoadBearing`：完整方法的「情境化运用」得分 **高于** 去掉意图推理的得分（**这条是本期质量保障的核心断言**）
- `scorerUsesDedicatedScopeAndClearsBeforeRun`：评测写入专用作用域且每次评测前清空（照 `MemoryRecallScorer` 的既有纪律）

- [ ] **Step 3: 跑测试确认失败**

Run: `mvn -B test -o -Dtest=MindStateScorerTest`
Expected: 编译失败

- [ ] **Step 4: 实现打分器与评测集**

`MindStateScorer` 照 `MemoryRecallScorer` 的两阶段形态：
- 第一阶段：把评测集的全部记忆原文与状态写入**专用作用域**
- 第二阶段：逐条用「当前上下文」发起**意图驱动**召回，度量「情境化运用」—— 判据是：召回到的状态是否被正确引用、引用是否与当前处境一致
- 每次评测前清空专用作用域

`MindStateAblationScorer`：
- 对同一评测集跑两遍：一遍走完整路径（意图驱动），一遍**显式关闭意图推理**（退化为原话检索）
- 输出两者的差值

评测集 `core/eval/mind_state-eval.txt` 格式照 `core/eval/memory_recall-eval.txt`；内容取文章里的「面试焦虑 / 想独处」场景（**至少 3 条**样本，覆盖：情绪状态命中、关系转折点命中、偏好命中三个维度）。

- [ ] **Step 5: 跑测试确认通过**

Run: `mvn -B test -o -Dtest=MindStateScorerTest`
Expected: PASS —— 含 `ablationShowsIntentReasoningIsLoadBearing` 这条

- [ ] **Step 6: 跑全量确认未回退**

Run: `mvn -B test -o`
Expected: PASS

- [ ] **Step 7: 提交**

```bash
git add core/cloud/src/main/java/com/company/bj/voice/cloud/eval core/cloud/src/test/java/com/company/bj/voice/cloud/eval core/eval/mind_state-eval.txt core/eval/mind_state_ablation-eval.txt
git commit -m "feat(voice): add mind state scorer and intent ablation gate"
```

---

### Task 13: 应用 · 术语表与收敛路径 ADR

**Files:**
- Create: `docs/GLOSSARY.md`
- Create: `docs/adr/ADR-00X-memory-contract-convergence.md`
- Modify: `docs/known-limitations.md`

**Interfaces:**
- Consumes: 无
- Produces: ADR 与术语表

- [ ] **Step 1: 写术语表**

`docs/GLOSSARY.md` 定义并区分四个易混概念：

| 概念 | 口径 |
|---|---|
| **画像**（`UserProfile`） | 静态标签集合：称呼、语气、话题权重、忌讳、情绪基线；更新是异步增量 |
| **心智状态**（`MindStateEntry`） | 可更新的**推断判断流**：按维度组织，带置信度与时间戳，可纠正、可删除、有溯源 |
| **情景证据** | 原始交互与事件：客观事实，不可变 |
| **知识库** | 外部世界事实：只读，与心智状态**严格分离** |

每条注明「存储在哪 / 谁写 / 谁读 / 可否纠正」。

- [ ] **Step 2: 写 ADR**

`docs/adr/ADR-00X-memory-contract-convergence.md`（编号取该目录下一个未用的序号），照 `docs/adr/README.md` 规定的格式（选项 / 选定 / 理由 / 未选原因 / 代价）：

- **选项 A**：本期不统一两套记忆契约，只做契约对齐（**选定**）
- **选项 B**：本期把应用的记忆副本换成平台的（未选原因：平台构件未发布，跨仓依赖在 clone 场景下不可解析；且会动 `LongTermStore`/`MemoryRecord`/`ScopeResolver` 及其全部实现与调用方，回归风险高）
- **选项 C**：本期在应用里新建隔离子包（未选原因：会加剧重复，与「成体系」目标相反）
- **代价**：两套心智状态实现需手工保持一致 —— 由契约对齐文档 + 双向测试守住
- **收敛路径**：待平台构件发布到公共仓库后，把应用侧记忆契约替换为 `agent-platform-spi` 的实现，作为**独立变更**执行，走完整 spec 流程

- [ ] **Step 3: 登记已知限制**

在应用侧 `docs/known-limitations.md` 追加一条「两套记忆契约并存」，内容与 Task 7 的底座侧条目**语义一致**（措辞可不同，事实必须一致）。

- [ ] **Step 4: 跑文档一致性门禁**

Run: `mvn -B test -o`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add docs/GLOSSARY.md docs/adr docs/known-limitations.md
git commit -m "docs(voice): record glossary and memory contract convergence ADR"
```

---

### Task 14: 两仓契约一致性交叉校验

**Files:**
- Create: `core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/CrossRepoContractConsistencyTest.java`
- Modify: `docs/contracts/mind-state-contract.md`（两仓各一份，内容逐字相同）

**Interfaces:**
- Consumes: 底座 `docs/contracts/mind-state-contract.md` 与应用侧同名文档
- Produces: 交叉校验测试

- [ ] **Step 1: 写失败测试**

`CrossRepoContractConsistencyTest.java`：
- 读取**底座**文档路径 `D:\myproject\.worktrees\agent-platform-mindstate\docs\contracts\mind-state-contract.md`（**绝对路径**在 CI 上不可用 → 故此测试**不**读底座文件；改为读取**应用侧**文档，并断言其内容与底座契约**由 Task 6 的底座测试**独立保证）
- 实际断言项：
  - 应用侧 `MindStateEntry` 的 record component 名单 == 文档 `mindStateRecordFields`
  - 应用侧 `MindStateDimension` 的 label 集合 == 文档 `dimensions`
  - 应用侧 `ReasonedIntent` 的 record component 名单 == 文档 `intentFields`
  - 应用侧 `IntentReasoner` 与底座 `IntentReasoningPort` 的**方法名与参数个数**一致（用反射比对方法名列表）

**说明**：真正的跨仓一致性由**两份逐字相同的文档** + **两侧各自的「文档 ↔ 代码」测试**共同保证 —— 底座侧是 Task 6 的测试，应用侧是 Task 8 的测试。本任务额外加一条：**两份文档文件的 SHA-256 必须相同**（用一个 `contract-shape` 块指纹断言），防止文档被单侧改动。

- [ ] **Step 2: 跑测试确认失败**

Run: `mvn -B test -o -Dtest=CrossRepoContractConsistencyTest`
Expected: FAIL —— 两份文档指纹不一致（应用侧副本此时是 Task 8 写的版本，与底座 Task 6 的版本可能有差异）

- [ ] **Step 3: 对齐两份文档**

把应用侧 `docs/contracts/mind-state-contract.md` 替换为底座侧的**逐字副本**（`contract-shape` JSON 块必须逐字相同），并在两侧文档中**同时**标注 `createdAt` 的类型差异说明。

Run: `mvn -B test -o -Dtest=CrossRepoContractConsistencyTest`
Expected: PASS

- [ ] **Step 4: 跑两侧测试确认通过**

Run（应用侧）: `mvn -B test -o -Dtest=CrossRepoContractConsistencyTest,MindStateContractAlignmentTest`
Run（底座侧）: `mvn -B test -o -pl agent-platform-core -Dtest=MindStateContractAlignmentTest`
Expected: 两侧 PASS

- [ ] **Step 5: 提交（两个仓库各一次）**

应用侧：
```bash
git add core/cloud/src/test/java/com/company/bj/voice/cloud/memory/mindstate/CrossRepoContractConsistencyTest.java docs/contracts/mind-state-contract.md
git commit -m "test(voice): add cross repo contract consistency check"
```

底座侧：
```bash
git add docs/contracts/mind-state-contract.md
git commit -m "docs(platform): align contract doc with voice counterpart"
```

---

### Task 15: 两仓全量回归

**Files:** 无（只跑不改）

- [ ] **Step 1: 底座全量回归**

前置：**先启动 Docker Desktop**（`docker version` 能返回 Server 版本），并确认 `pgvector/pgvector:pg16` 在本地镜像缓存中（否则 pgvector 集成测试整类跳过，契约清单校验会红）。

Run（在 `D:\myproject\.worktrees\agent-platform-mindstate`）：`mvn -B clean test -o`
Expected: BUILD SUCCESS —— 15 个模块全绿，耗时约 31 分钟

- [ ] **Step 2: 底座端到端测试**

Run: `mvn -B verify -pl agent-platform-e2e -am -o`
Expected: BUILD SUCCESS

- [ ] **Step 3: 应用云端全量回归**

Run（在 `D:\myproject\.worktrees\voice-companion-mindstate\core\cloud`）：`mvn -B clean test -o`
Expected: BUILD SUCCESS —— 既有 357 个测试 + 新增测试全绿，**无跳过数增加**

- [ ] **Step 4: 应用端侧与协议一致性回归**

Run: `python -m pytest core/tests -q --tb=short`
Expected: PASS。**注意**：排除 `core/tests/e2e/test_llm_path_e2e.py` 的两条**既有失败**（干净 main 上同样失败，非本次引入），其余全绿。

Run: `powershell -ExecutionPolicy Bypass -File core/scripts/validate-protocol.ps1`
Expected: PASS

- [ ] **Step 5: 记录回归结果**

把两个仓库的测试计数与结果追加到 `.superpowers/sdd/` 的 ledger（不进版本库）。

---

### Task 16: 交付、合并与推送

**Files:** 无（只做版本控制动作）

- [ ] **Step 1: 两仓工作树检查**

Run（两仓各一次）：`git status --short`
Expected: 只有预期的改动，无意外文件

- [ ] **Step 2: 提交剩余改动**

若 Task 15 产生了需要提交的产物（如门禁报告），单独提交。

- [ ] **Step 3: 推送分支**

Run（两仓各一次）：`git push -u origin feature/bionic-memory-mind-state`
Expected: 推送成功（**这一步是仓库外副作用 —— 已获用户明确授权**）

- [ ] **Step 4: 合并到 main**

Run（两仓各一次）：
```bash
git checkout main
git pull --ff-only origin main
git merge --no-ff feature/bionic-memory-mind-state -m "feat(memory): add bionic memory mind state layer and intent driven recall"
git push origin main
```
Expected: 合并无冲突，推送成功

- [ ] **Step 5: 清理 worktree**

Run（两仓各一次）：`git worktree remove "D:\myproject\.worktrees\<name>"`
Expected: worktree 移除，分支已合并

---

## 自检结果（写完计划后逐项核对）

**1. 规格覆盖**：8 个 Requirement 组（3 新能力 + 3 改能力）逐条映射到任务：
- `memory-mind-state`（5 Requirement）→ Task 1（契约）、Task 3（实现）、Task 8（应用实现）、Task 11（闸与提炼）✅
- `memory-intent-reasoning`（4 Requirement）→ Task 1（契约）、Task 4（实现）、Task 9（应用实现）✅
- `memory-retrieval-by-intent`（4 Requirement）→ Task 10（意图驱动召回）✅
- `agent-memory-layers`（改）→ Task 5（第五层装配）✅
- `voice-memory-assembly`（改）→ Task 10（意图为输入）、Task 11（纠正删除入口）、Task 13（ADR）✅
- `pluggable-layer-ports`（改）→ Task 1、Task 2、Task 5（端口族形态 + 能力探测项）✅
- ADR / 术语表 / 已知限制 → Task 6、Task 7、Task 13✅
- 端到端验证与归档 → 第 9 步流程动作 ✅

**2. 步骤粒度**：每步一个可执行动作 + 一个可检查结果；无「处理边界情况」「补充校验」类空步骤。

**3. 类型一致性**：`MindStateRecord`（底座，`Instant`）与 `MindStateEntry`（应用，`long`）**故意不同**，且在两份对齐文档中**显式声明**该差异 —— 由 Task 14 的指纹断言保证两侧文档一致、由 Task 6/8 的测试保证「文档 ↔ 代码」一致。

**4. Review Focus**：8 项均有对应任务的测试承载 —— 1→Task 10、2→Task 8、3→Task 10、4→Task 4、5→Task 8/11、6→Task 6/8/14、7→Task 4/9、8→Task 10/15 ✅

**5. 比例**：16 个任务、约 90 个步骤，对应 9 组 35 张卡 + 8 个 Requirement —— 计划比规格长，但每个步骤都携带了「实现者无法自行决定的信息」（签名、常量值、表名、断言语义），非规格复述。
