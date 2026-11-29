# Loop 多智能体闭环 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 `agent-platform` 上新增闭环层（`agent-platform-loop`），让「用例变红 → 取证 → 提单 → AI 修复 → MR → CI → 独立复验 → 沉淀为回归资产」这条链路能无人干预跑完。

**Architecture:** 闭环层落在既有 17 层架构之外，新增三个模块层次：`spi/loop` 放契约（推进权矩阵为代码常量）、`core/capability/loop` 放状态裁决与编排、`adapter/loop` 放实现（JDBC / Gitea / GitLab）。任务表是唯一交接介质，状态流转由三道守卫依次裁决，证据与版本是准入条件。

**Tech Stack:** JDK 21 · Spring Boot 3.3.5 · AgentScope Java 2.0.4（既有内核）· PostgreSQL 16 + pgvector · Flyway · JUnit 5 · Testcontainers · Selenium 4（Web 用例）· Gitea（本地验证）/ GitLab（生产）

**Spec:** `d:\myproject\openspec\changes\add-loop-multi-agent-closure\`（`proposal.md` / `design.md` / `tasks.md` / `specs/`）

**代码仓库：** `d:\myproject\.worktrees\agent-platform-loop`（分支 `feature/loop-multi-agent-closure`，基线 `b7ee598`）

---

## Global Constraints

以下约束来自 spec，逐条适用于每个任务，**不因任务而异**：

| # | 约束 | 精确值 |
|---|---|---|
| G1 | Java 版本 | `21`（`maven.compiler.release=21`） |
| G2 | 端口位置 | 契约在 `agent-platform-spi`，实现在 `agent-platform-adapter`，装配在 `agent-platform-core`（ADR-0001） |
| G3 | 端口零框架依赖 | `spi` 层**禁止**出现 Spring 类型、厂商 SDK 类型、AgentScope 类型；由 `SpiPurityTest` 扫描字节码强制 |
| G4 | 厂商 SDK 边界 | 仅 `adapter` 层可引用厂商 SDK；`core` 层不得引用 |
| G5 | 降级必须显式 | 每个端口的降级实现必须存在；`PortCapability.DEGRADED` 如实声明；**无扫描器时拒绝而非放行**（ADR-0002） |
| G6 | 推进权矩阵 | `static final` 常量，**禁止**配置化、**禁止**提示词化（ADR-0011） |
| G7 | 任务表语义 | **只追加，不更新**；契约层**不提供**更新状态的接口 |
| G8 | Git 平台端口 | 动作恰为 `openIssue` / `submitFix` / `triggerBuild`，**不含 `merge`**（ADR-0012） |
| G9 | 证据是准入条件 | 缺证据即拒绝流转；**被拒绝的流转不产生任何状态记录** |
| G10 | 命名 | 无拼音；Boolean 字段无 `is` 前缀；常量全大写下划线；方法名 ≤ 50 字符 |
| G11 | 魔法值 | 一律 `static final` 常量或枚举；表名、缓存 key、topic 必须常量化 |
| G12 | 异常 | 自定义异常继承 `RuntimeException`；`catch` 块必须记录日志或抛出 |
| G13 | 方法长度 | 方法体 ≤ 80 行，超出按「可独立命名的业务动作」提取私有方法 |
| G14 | 公共方法 Javadoc | 公共方法必须有 `@param` / `@return` / `@throws`；注释解释「为什么」不解释「是什么」 |
| G15 | 消息语义 | `MessageBusPort.poll` 是**取走即消费**；不可用「每次返回全部」的写法 |
| G16 | 端口无实现 | 装配期**明确报错**，不静默降级为空实现 |
| G17 | 日期格式 | `yyyy-MM-dd HH:mm:ss`（小写 `yyyy`），禁止 `YYYY` |
| G18 | 金额精度 | `BigDecimal`，禁止 `double` / `float` |

---

## Review Focus

spec 隐含但任何单个任务的测试都可能漏掉的输入与失效模式，按「最可能咬到人」排序。**每一条都必须在拥有该代码的任务里补一条对应的测试**（已在各任务的步骤中标注）。

| # | 输入 / 失效模式 | 合理预期 | 归属任务 |
|---|---|---|---|
| R1 | **并发推进同一任务项** —— 两个角色同时推状态 | 只有一条成功，另一条得到可定位的冲突错误；**不产生两条状态记录** | Task 2 |
| R2 | **消息丢失** —— 流转通知发不出去 | 任务项状态不丢；轮询能发现待处理项 | Task 2 |
| R3 | **证据字段存在但值为空串** —— 「有字段」不等于「有内容」 | 视为缺失，拒绝流转 | Task 2 |
| R4 | **版本三元组只有一半** —— 有 targetBuild 无 deployedBuild | 拒绝复验，且错误信息指明缺哪一半 | Task 2 |
| R5 | **同一问题重复提单** —— 相同标题提两次 | 生成两个任务项，**不覆盖既有任务项** | Task 1 / Task 3 |
| R6 | **AI 修复失败** —— 修复引入新问题 | 链路走到 `reopen` 而非 `resolve`；`reopen` 必须带与首次失败的对比证据 | Task 7 |
| R7 | **Git 平台返回异常** —— 提单 / 触发构建失败 | 抛可定位错误；**不得把失败当作成功推进状态** | Task 3 |
| R8 | **证据包含与当前状态无关的字段** | 拒绝 —— 证据集合必须与该状态的准入清单匹配 | Task 2 |
| R9 | **跨租户查询** —— 按状态查询时 | 不返回其他租户的任务项 | Task 3 |
| R10 | **端口未选定实现** —— 部署配置漏配 | 装配期明确报错，**不静默降级** | Task 4 |

---

## 文件结构

### 新增：`agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/loop/`

| 文件 | 职责 |
|---|---|
| `LoopTaskTablePort.java` | 任务表契约 —— 追加式写入、轨迹查询、按状态与角色查询、版本三元组读写 |
| `LoopStateMachine.java` | 六状态、四角色、**推进权矩阵常量**、可推进状态查询 |
| `LoopState.java` | 状态枚举（`TODO`/`DONE`/`RESOLVE`/`REOPEN`/`BLOCK`/`REJECT`） |
| `LoopRole.java` | 角色枚举（`FIND`/`FIX`/`VERIFY`/`BUSINESS`/`SUPERVISOR`） |
| `LoopStateRecord.java` | 一次状态变化的记录（状态、角色、证据包、版本三元组、时间） |
| `EvidenceBundle.java` | 证据包（字段 map + 采集方 + 采集时间） |
| `EvidenceRequirements.java` | 各状态的必填证据清单 |
| `VersionBinding.java` | 版本三元组（代码提交 / 目标构建 / 部署构建 / 复验环境） |
| `GitPlatformPort.java` | Git 平台契约 —— 三动作，不含 merge |
| `LoopTaskTableException.java` | 任务表失败异常（零技术栈类型） |

### 新增：`agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/loop/`

| 文件 | 职责 |
|---|---|
| `StateTransitionGuard.java` | 守卫一 —— 推进权判定 |
| `EvidenceAdmissionGuard.java` | 守卫二 —— 证据准入 |
| `VersionConsistencyGuard.java` | 守卫三 —— 版本一致性 |
| `LoopTaskTableService.java` | 编排三道守卫，追加式写入 |
| `LoopOrchestrator.java` | 四条 Loop 的协作与异步流转 |
| `FailureClassifier.java` | 四类失败分类与分流 |

### 新增：`agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/`

| 文件 | 职责 |
|---|---|
| `jdbc/JdbcLoopTaskTableAdapter.java` | PostgreSQL 持久化 |
| `git/GitPlatformAdapterSupport.java` | 两个 Git 实现共享的 DTO 与错误映射 |
| `git/GiteaAdapter.java` | Gitea 实现 |
| `git/GitLabAdapter.java` | GitLab 实现 |

### 新增：`agent-platform-loop-demo/`

被测应用 + 四条 Loop 的 AgentSpec + 端到端验证脚本。

---

## Task 1: SPI 契约层

**Files:**
- Create: `agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/loop/` 下 10 个文件（见上表）
- Test: `agent-platform-spi/src/test/java/io/github/itaudio/agentplatform/spi/loop/LoopStateMachineTest.java`
- Test: `agent-platform-spi/src/test/java/io/github/itaudio/agentplatform/spi/loop/EvidenceRequirementsTest.java`

**Interfaces:**
- Consumes: 无（首批任务）
- Produces:
  - `LoopState` 枚举：`TODO` / `DONE` / `RESOLVE` / `REOPEN` / `BLOCK` / `REJECT`
  - `LoopRole` 枚举：`FIND` / `FIX` / `VERIFY` / `BUSINESS` / `SUPERVISOR`
  - `LoopStateMachine.canAdvance(LoopRole role, LoopState target) -> boolean`
  - `LoopStateMachine.allowedTargets(LoopRole role) -> Set<LoopState>`
  - `EvidenceRequirements.requiredFor(LoopState state) -> List<String>`
  - `LoopTaskTablePort`：`appendStateRecord(String taskId, LoopStateRecord record)` / `trajectory(String taskId) -> List<LoopStateRecord>` / `currentState(String taskId) -> LoopStateRecord` / `findTasks(LoopState state, LoopRole role) -> List<String>` / `bindVersion(String taskId, VersionBinding binding)`
  - `GitPlatformPort`：`openIssue(IssueRequest) -> String` / `submitFix(FixSubmission) -> String` / `triggerBuild(String fixRef) -> String`

- [ ] **Step 1: 写失败的推进权矩阵测试**

```java
@Test
void 推进权矩阵_笛卡尔积全量覆盖() {
    // 5 角色 × 6 状态 = 30 条断言，逐条断言 canAdvance 的结果
    assertTrue(LoopStateMachine.canAdvance(LoopRole.FIND, LoopState.TODO));
    assertFalse(LoopStateMachine.canAdvance(LoopRole.FIND, LoopState.DONE));
    // ... 其余 28 条
}
```

Run: `mvn -B test -pl agent-platform-spi -Dtest=LoopStateMachineTest`
Expected: FAIL —— `LoopStateMachine` 不存在

- [ ] **Step 2: 确认失败**

Expected: 编译错误 `找不到符号: 类 LoopStateMachine`

- [ ] **Step 3: 实现 `LoopState` 与 `LoopRole` 枚举**

每个枚举成员带一句 Javadoc 说明该状态的**进入条件**（不是复述名字）。

- [ ] **Step 4: 实现 `LoopStateMachine`**

矩阵为 `private static final Map<LoopRole, Set<LoopState>>`，`SUPERVISOR` 映射到 `Set.of()`（空集）。
`allowedTargets` 返回不可变集合。类级 Javadoc 必须写明**为什么是代码常量而非配置**（引用 ADR-0011）。

- [ ] **Step 5: 跑测试确认通过**

Run: `mvn -B test -pl agent-platform-spi -Dtest=LoopStateMachineTest`
Expected: PASS

- [ ] **Step 6: 实现 `EvidenceRequirements`**

按 `LoopState` 返回必填字段清单。`TODO` → `failureStep` / `expectedResult` / `actualResult` / `environment` / `buildVersion` / `artifactRef` / `failureCategory`；`DONE` → `fixBranch` / `fixCommit` / `deployedBuild` / `targetBuild` / `selfTestResult`；`RESOLVE` → `verifyBuild` / `executionRecord` / `artifactRef` / `originFailureRef`；`REOPEN` → `newFailureStep` / `reproducePath` / `comparisonRef` / `verifyBuild`；`BLOCK` → `missingCondition` / `releaseCondition` / `affectedScope`；`REJECT` → `adjudicator` / `businessRule` / `judgmentBasis`。

- [ ] **Step 7: 写 `EvidenceBundle` 的空串负例测试**（对应 R3）

```java
@Test
void 证据字段存在但值为空串时视为缺失() {
    EvidenceBundle bundle = EvidenceBundle.of("FIND", Instant.now())
            .with("failureStep", "")        // 字段在，值为空
            .with("expectedResult", "页面显示库存");
    assertFalse(bundle.satisfies(EvidenceRequirements.requiredFor(LoopState.TODO)));
}
```

- [ ] **Step 8: 实现 `EvidenceBundle` / `LoopStateRecord` / `VersionBinding`**

`EvidenceBundle.satisfies(List<String> required)` 的判定是「键存在 **且** 值非空白」。`with()` 返回新实例（不可变）。
`LoopStateRecord` 携带 `state` / `role` / `evidence` / `versionBinding` / `occurredAt`。
`VersionBinding` 携带 `codeCommit` / `targetBuild` / `deployedBuild` / `verifyEnvironment`。

- [ ] **Step 9: 写 `LoopTaskTablePort` 与 `GitPlatformPort` 契约**

`LoopTaskTablePort` **不得**包含任何更新状态的方法。`GitPlatformPort` 恰好三个方法，**不得**有 `merge`。
`LoopTaskTableException extends RuntimeException`，只携带字符串信息。

- [ ] **Step 10: 跑 SPI 纯度测试**

Run: `mvn -B test -pl agent-platform-spi -Dtest=SpiPurityTest`
Expected: PASS —— 新契约未引入 Spring / 厂商 / AgentScope 类型

- [ ] **Step 11: 提交**

```bash
git add agent-platform-spi
git commit -m "feat(loop): add closure layer SPI contracts with code-frozen advance matrix"
```

---

## Task 2: Core 状态裁决层

**Files:**
- Create: `agent-platform-core/src/main/java/io/github/itaudio/agentplatform/core/capability/loop/` 下 6 个文件
- Test: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/capability/loop/StateTransitionGuardTest.java`
- Test: `agent-platform-core/src/test/java/io/github/itaudio/agentplatform/core/capability/loop/LoopTaskTableServiceTest.java`

**Interfaces:**
- Consumes: Task 1 全部契约
- Produces:
  - `StateTransitionGuard.adjudicate(String taskId, LoopRole role, LoopState target, LoopStateRecord record) -> void`
  - `EvidenceAdmissionGuard.validate(LoopState target, LoopStateRecord record) -> void`
  - `VersionConsistencyGuard.validateForVerify(LoopStateRecord record) -> void`
  - `LoopTaskTableService.appendStateRecord(String taskId, LoopRole role, LoopState target, EvidenceBundle evidence, VersionBinding binding) -> void`
  - `FailureClassifier.classify(FailureObservation observation) -> FailureCategory`

- [ ] **Step 1: 写失败的推进权拒绝测试**

```java
@Test
void fix角色推进到resolve被拒绝且错误信息可定位() {
    IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> guard.adjudicate("t1", LoopRole.FIX, LoopState.RESOLVE, record));
    assertTrue(e.getMessage().contains("FIX"));
    assertTrue(e.getMessage().contains("RESOLVE"));
    assertTrue(e.getMessage().contains("DONE"));   // 该角色允许的状态集合
}
```

- [ ] **Step 2: 确认失败**

Expected: 编译错误 `找不到符号: 类 StateTransitionGuard`

- [ ] **Step 3: 实现 `StateTransitionGuard`**

判定顺序：**先推进权，后证据，后版本**。三者的顺序不可交换（证据清单随角色/状态而异，版本校验仅在复验路径有意义）。
拒绝时抛 `IllegalStateException`，消息含三要素：发起角色、目标状态、允许状态集合。

- [ ] **Step 4: 写失败的证据准入测试**（对应 R3、R8）

```java
@Test
void 缺证据时拒绝且不产生状态记录() {
    EvidenceBundle 缺 = EvidenceBundle.of("FIND", Instant.now()).with("failureStep", "x");
    assertThrows(IllegalArgumentException.class,
            () -> guard.adjudicate("t1", LoopRole.FIND, LoopState.TODO, recordWith(缺)));
    assertTrue(table.recordsOf("t1").isEmpty());   // 关键：拒绝后无记录
}

@Test
void 证据含无关字段时拒绝() {
    EvidenceBundle 多 = 完整证据().with("unrelatedField", "x");
    assertThrows(IllegalArgumentException.class, () -> guard.adjudicate(...));
}
```

- [ ] **Step 5: 实现 `EvidenceAdmissionGuard`**

`validate` 校验两件事：必填字段齐全（含非空白）、**不含该状态清单之外的字段**。
拒绝抛 `IllegalArgumentException`，消息含缺失字段名与所属状态。

- [ ] **Step 6: 写失败的版本一致性测试**（对应 R4）

```java
@Test
void 部署构建与目标构建不一致时拒绝复验() {
    VersionBinding 绑定 = new VersionBinding("c1", "build-42", "build-41", null);
    assertThrows(IllegalStateException.class, () -> guard.adjudicate(
            "t1", LoopRole.VERIFY, LoopState.RESOLVE, recordWith(绑定)));
}

@Test
void 缺少部署构建时拒绝登记复验环境() {
    VersionBinding 半截 = new VersionBinding("c1", "build-42", null, "staging");
    assertThrows(IllegalStateException.class, () -> guard.adjudicate(...));
}
```

- [ ] **Step 7: 实现 `VersionConsistencyGuard`**

仅在目标状态为 `RESOLVE` 或 `REOPEN` 时校验。`deployedBuild` 与 `targetBuild` 不一致即拒绝；`targetBuild` 存在而 `deployedBuild` 缺失也拒绝。

- [ ] **Step 8: 实现 `LoopTaskTableService`**

编排三道守卫：先 `adjudicate`，通过后调 `appendStateRecord`。**守卫抛异常时不得有任何写入**（顺序保证）。
`appendStateRecord` 生成 `recordId` 与 `occurredAt`。

- [ ] **Step 9: 写失败的并发推进测试**（对应 R1）

```java
@Test
void 同一任务项并发推进只有一条成功() throws Exception {
    // 两个线程同时推进同一 taskId 到不同状态
    // 断言：恰好一条成功，另一条抛可定位异常；总记录数为 1
}
```

- [ ] **Step 10: 实现并发防护**

`LoopTaskTableService.appendStateRecord` 对同一 `taskId` 加锁（`ConcurrentHashMap` 的 per-key 锁或 `synchronized` 于分片）。
**实现方式由执行者选择**，但必须让测试转绿。

- [ ] **Step 11: 实现 `FailureClassifier`**

`FailureCategory` 枚举四值：`CODE_DEFECT` / `SCRIPT_INVALID` / `CONFIG_ERROR` / `CONDITION_MISSING`。
分类入参是 `FailureObservation`（失败步骤、错误类型、是否涉及配置、是否环境受阻）。
`CONDITION_MISSING` 的分流目标是 `block`，不是修复路径。

- [ ] **Step 12: 实现 `LoopOrchestrator`**

职责：按状态路由到对应角色；**消息只作通知**；提供 `pollPending(state, role)` 供消息丢失后的恢复。
不实现具体角色的内部逻辑 —— 那是四条 Loop 的 AgentSpec 的事。

- [ ] **Step 13: 跑 core 模块全量测试**

Run: `mvn -B test -pl agent-platform-core`
Expected: PASS

- [ ] **Step 14: 提交**

```bash
git add agent-platform-core
git commit -m "feat(loop): add state transition guards with admission and version consistency checks"
```

---

## Task 3: Adapter 实现层

**Files:**
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/jdbc/JdbcLoopTaskTableAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/git/GitPlatformAdapterSupport.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/git/GiteaAdapter.java`
- Create: `agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/git/GitLabAdapter.java`
- Create: `agent-platform-adapter/src/main/resources/db/migration/V1__loop_task_table.sql`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/GitPlatformContract.java`
- Test: `agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/GitPlatformContractTest.java`

**Interfaces:**
- Consumes: Task 1 的 `LoopTaskTablePort` / `GitPlatformPort`
- Produces:
  - `JdbcLoopTaskTableAdapter(String jdbcUrl, String username, String password)`，实现 `LoopTaskTablePort`
  - `GiteaAdapter(String baseUrl, String token)`、`GitLabAdapter(String baseUrl, String token)`，实现 `GitPlatformPort`

- [ ] **Step 1: 写共享契约测试套件**

`GitPlatformContract` 定义为**参数化**的共享断言（G3 要求契约在 `spi`，但契约**测试**按既有约定放 `adapter/src/test/.../contract/`）。
断言三项：① `openIssue` 返回可用的 issue 标识；② `submitFix` 返回 MR 标识且携带分支与提交；③ `triggerBuild` 返回构建标识。

- [ ] **Step 2: 写失败的 Gitea 契约测试**

```java
@ParameterizedTest
@MethodSource("implementations")
void openIssue返回可用标识(GitPlatformPort port) { ... }

static Stream<GitPlatformPort> implementations() {
    return Stream.of(new GiteaAdapter(baseUrl, token), new GitLabAdapter(gitlabUrl, gitlabToken));
}
```

- [ ] **Step 3: 确认失败**

Expected: 编译错误 `找不到符号: 类 GiteaAdapter`

- [ ] **Step 4: 实现 `GitPlatformAdapterSupport`**

两个实现的共享部分：HTTP 调用、错误映射、DTO 转换。
**关键**：`GitPlatformPort` 的方法签名与异常类型**不得出现厂商类型** —— GitLab 的 MR 标识与 Gitea 的 PR 标识在契约层统一为 `String`。

- [ ] **Step 5: 实现 `GiteaAdapter`**

`openIssue` → Gitea Issues API；`submitFix` → 创建分支 + 提交 + PR；`triggerBuild` → 触发 Actions workflow。
`submitFix` 必须把 `selfTestResult` 写入 PR 描述 —— 这是「交付证据」落到 Git 平台的形态。

- [ ] **Step 6: 实现 `GitLabAdapter`**

对应 GitLab Issues / Merge Requests / Pipelines。
**不实现 merge** —— 端口不提供该方法，实现也不提供。

- [ ] **Step 7: 写端口动作集合的断言**

```java
@Test
void 端口动作集合恰为三个且不含合并() {
    Set<String> 方法名 = Arrays.stream(GitPlatformPort.class.getDeclaredMethods())
            .map(Method::getName).collect(Collectors.toSet());
    assertEquals(Set.of("openIssue", "submitFix", "triggerBuild"), 方法名);
}
```

- [ ] **Step 8: 实现 `JdbcLoopTaskTableAdapter`**

写入即追加（`INSERT`，**不是 `UPDATE`**）。`currentState` 取 `ORDER BY occurred_at DESC LIMIT 1`。
`findTasks` 用 `JOIN` 按状态与角色过滤，**并按 `tenant_id` 过滤**（对应 R9）。

- [ ] **Step 9: 写迁移脚本**

两表：`loop_task` / `loop_state_record`，外键 + 查询索引 `idx_loop_state_state_role`。
`tenant_id` 字段**本期单租户但先立**，避免后续改表。

- [ ] **Step 10: 写持久化测试**

用 Testcontainers 起 PostgreSQL（既有 `PgVectorLongTermStoreIntegrationTest` 是可参考的样例）。
断言：① 追加三条记录后 `trajectory` 返回三条；② `currentState` 返回最后一条；③ **首次失败记录仍在**（追加式语义的核心断言）。

- [ ] **Step 11: 跑 adapter 模块测试**

Run: `mvn -B test -pl agent-platform-adapter`
Expected: PASS（Testcontainers 无 Docker 时自动跳过，不算失败）

- [ ] **Step 12: 提交**

```bash
git add agent-platform-adapter
git commit -m "feat(loop): add JDBC task table and GitLab/Gitea platform adapters"
```

---

## Task 4: 平台集成

**Files:**
- Modify: `pom.xml`（增列两个模块）
- Create: `agent-platform-loop/pom.xml`
- Create: `agent-platform-loop/src/main/java/.../loop/LoopCapability.java`
- Modify: `agent-platform-server/src/main/resources/application.yml`（端口实现配置项）
- Test: `agent-platform-loop/src/test/java/.../loop/LoopAssemblyTest.java`

**Interfaces:**
- Consumes: Task 2、Task 3 的全部实现
- Produces: 端口标识 `loop.task.table` / `loop.git.platform`，实现标识 `loop.task.table.jdbc` / `loop.git.platform.gitea` / `loop.git.platform.gitlab`

- [ ] **Step 1: 写失败的装配期校验测试**

```java
@Test
void 未选定任务表实现时装配期报错() {
    // 部署配置缺少 loop.task.table 的 implementation
    assertThrows(..., () -> assemble(...));
}

@Test
void 任务表端口无实现时不静默降级() {
    // 断言装配快照中未出现降级实现标记（G5 / G16）
}
```

- [ ] **Step 2: 确认失败**

Expected: 编译错误或断言失败

- [ ] **Step 3: 创建 `agent-platform-loop` 模块**

pom 继承父 pom 的 `${java.version}` 与 Enforcer 配置。**adapter 层若引用厂商 SDK**，须照既有 `agent-platform-adapter/pom.xml` 的写法豁免 harness 封杀规则。

- [ ] **Step 4: 实现 `LoopCapability`**

参考既有 `MultiAgentCapability` 的写法：`id()` / `validate(CapabilityContext)` / `apply(CapabilityContext, AgentBuilder)`。
`apply` 中登记三道守卫与编排服务。
**能力标识**：`loop.closure`。

- [ ] **Step 5: 注册端口实现**

接入既有 `DefaultPortRegistry` 装配机制（`registerSupplier`）。
实现标识：任务表 `loop.task.table.jdbc`；Git 平台 `loop.git.platform.gitea` / `loop.git.platform.gitlab`。

- [ ] **Step 6: 增加部署配置项**

```yaml
agent-platform:
  ports:
    loop-task-table:
      implementation-id: loop.task.table.jdbc
    loop-git-platform:
      implementation-id: loop.git.platform.gitea
```

- [ ] **Step 7: 跑 Enforcer 门禁**

Run: `mvn -B clean install -DskipTests`
Expected: PASS —— 分层依赖方向、厂商 SDK 边界、Java 版本全部通过

- [ ] **Step 8: 跑集成测试**

Run: `mvn -B verify -pl agent-platform-loop -am`
Expected: PASS

- [ ] **Step 9: 提交**

```bash
git add pom.xml agent-platform-loop agent-platform-server
git commit -m "feat(loop): wire closure layer into platform assembly"
```

---

## Task 5: Demo 被测应用

**Files:**
- Create: `agent-platform-loop-demo/pom.xml`
- Create: `agent-platform-loop-demo/src/main/java/.../DemoApplication.java`
- Create: `agent-platform-loop-demo/src/main/java/.../ProductController.java`
- Create: `agent-platform-loop-demo/src/main/java/.../ProductService.java`
- Test: `agent-platform-loop-demo/src/test/java/.../ProductServiceTest.java`
- Test: `agent-platform-loop-demo/src/test/java/.../WebRegressionTest.java`（Selenium）

**Interfaces:**
- Consumes: 无
- Produces: HTTP 端点 `GET /api/products/{id}`（正常路径）与 `GET /api/products/{id}/name`（错误路径）；三个可复现缺陷点

- [ ] **Step 1: 写失败的业务测试（三个缺陷各一条）**

```java
@Test
void 空列表时求和应返回零而非抛异常() { ... }   // 缺陷一：空指针
@Test
void 折扣计算应基于原价() { ... }                  // 缺陷二：断言错
@Test
void 名称应来自配置而非硬编码() { ... }            // 缺陷三：配置读取错
```

- [ ] **Step 2: 确认失败**

Run: `mvn -B test -pl agent-platform-loop-demo`
Expected: FAIL —— 三个缺陷各触发一条失败

- [ ] **Step 3: 实现最小应用**

一个 `@RestController` + 一个 `@Service`。**缺陷要真实存在于业务代码里**，不能靠开关控制 —— 否则修复无法验证。

- [ ] **Step 4: 写 Selenium 用例**

三条用例驱动本地 Chrome（已装，**不需下载浏览器**）访问两个端点，断言页面内容。
用 `WebDriverManager` 或直接指向已装的 Chrome 二进制。

- [ ] **Step 5: 确认用例在缺陷存在时失败**

Run: `mvn -B test -pl agent-platform-loop-demo -Dtest=WebRegressionTest`
Expected: FAIL —— 三条用例全红

- [ ] **Step 6: 写 Dockerfile**

供 CI 构建被测应用镜像。

- [ ] **Step 7: 提交**

```bash
git add agent-platform-loop-demo
git commit -m "feat(loop-demo): add disposable app under test with three reproducible defects"
```

---

## Task 6: 四条 Loop 的 AgentSpec 定义

**Files:**
- Create: `agent-platform-loop-demo/src/main/resources/loop/find-loop.yaml`
- Create: `agent-platform-loop-demo/src/main/resources/loop/fix-loop.yaml`
- Create: `agent-platform-loop-demo/src/main/resources/loop/verify-loop.yaml`
- Create: `agent-platform-loop-demo/src/main/resources/loop/asset-loop.yaml`
- Test: `agent-platform-loop-demo/src/test/java/.../LoopAgentSpecDocumentTest.java`

**Interfaces:**
- Consumes: Task 5 的端点与工具名、Task 1 的工具标识
- Produces: 四份 AgentSpec，供 `agent-platform-server` 装配

- [ ] **Step 1: 写失败的 schema 校验测试**

参考既有 `AgentSpecExampleDocumentTest`，让四份 YAML 走真实的解析器与 `CapabilityConfigSchema` 逐字比对。

- [ ] **Step 2: 确认失败**

Expected: 校验失败（文件不存在或键不匹配）

- [ ] **Step 3: 写 `find-loop.yaml`**

能力：`memory.shortterm`、`skills`、`permission`。
工具权限：`loop.task.read` ALLOW、`loop.task.append-todo` ALLOW、`git.issue.open` ALLOW、`web.execute` ALLOW。
系统提示必须写明「分类只能取四类之一」与「只能推进到 todo」。

- [ ] **Step 4: 写 `fix-loop.yaml`**

工具权限含 `git.repo.commit` / `git.mr.create` / `build.trigger` ALLOW，**`git.merge` DENY**。
系统提示必须写明「不能推进到验收通过状态，也不能合并代码」。

- [ ] **Step 5: 写 `verify-loop.yaml`**

工具权限：`loop.task.read` / `loop.task.append-verify` / `web.execute` 全部 ALLOW。
系统提示必须写明「版本不一致时不得复验」。

- [ ] **Step 6: 写 `asset-loop.yaml`**

`skills` 能力配置 `requireApproval: true`、`scanEnabled: true`。
工具权限：`skill.candidate.create` REQUIRE_APPROVAL。

- [ ] **Step 7: 跑 schema 校验测试**

Run: `mvn -B test -pl agent-platform-loop-demo -Dtest=LoopAgentSpecDocumentTest`
Expected: PASS

- [ ] **Step 8: 提交**

```bash
git add agent-platform-loop-demo
git commit -m "feat(loop): declare four loop agents with scoped tool permissions"
```

---

## Task 7: 端到端验证

**Files:**
- Create: `agent-platform-loop-demo/scripts/verify-loop-closure.ps1`
- Create: `agent-platform-loop-demo/docker/loop-verify.compose.yml`
- Create: `agent-platform-loop-demo/docs/memory-requirements.md`
- Test: 脚本自身的断言即测试

**Interfaces:**
- Consumes: Task 4、Task 6 全部产物
- Produces: 一条命令的闭环验证

- [ ] **Step 1: 写验证脚本骨架**

按 `design.md` 的脚本骨架实现，断言三件事：
① 状态轨迹完整（≥ 3 条）；② 首次失败记录仍在（追加式语义）；③ 若终态为 `resolve` 则 `deployedBuild == targetBuild`。

- [ ] **Step 2: 写最小 compose**

四个服务：`postgres`、`gitea`、`demo`、`platform`。
**不含 rabbitmq** —— 消息总线走内存降级实现（任务表是唯一真源）。

- [ ] **Step 3: 写内存约束文档**

本机实测 7.9GB / 1.2GB 可用；链路需 ~1.8GB。写明最小 4GB 与释放步骤。

- [ ] **Step 4: 跑一次闭环，观察失败点**

Run: `pwsh -File agent-platform-loop-demo/scripts/verify-loop-closure.ps1`
Expected: 失败或通过 —— 记录实际卡在哪一步

- [ ] **Step 5: 逐个修复直到脚本跑通**

**注意**（对应 R6）：AI 修复不一定一次成功。若终态是 `reopen` 而非 `resolve`，脚本**应当接受** —— `reopen` 路径的存在意义就是验证多次复验。脚本断言的是轨迹完整与证据链无缺环，**不是**断言终态一定是 `resolve`。

- [ ] **Step 6: 复跑确认稳定**

Run: 同上，连续跑两次
Expected: 两次都跑完，轨迹完整

- [ ] **Step 7: 提交**

```bash
git add agent-platform-loop-demo
git commit -m "test(loop): add end-to-end closure verification script and minimal compose"
```

---

## Task 8: 文档

**Files:**
- Create: `docs/layers/L18-loop-closure.md`
- Create: `docs/adr/ADR-0011-loop-state-machine-in-code.md`（已产出，需复核）
- Create: `docs/adr/ADR-0012-git-platform-port-dual-adapter.md`（已产出，需复核）
- Create: `docs/GLOSSARY.md`（已产出，需复核）
- Modify: `README.md`
- Modify: `docs/secondary-development.md`

- [ ] **Step 1: 复核 ADR-0011 / ADR-0012 与代码一致性**

检查：ADR 里提到的类名、端口标识、方法名与实际代码逐字一致。
**ADR-0011 声称「5 × 6 = 30 条断言」，Task 1 Step 1 必须真的写了 30 条** —— 不一致则改 ADR 或补测试。

- [ ] **Step 2: 写 `docs/layers/L18-loop-closure.md`**

沿用既有 `docs/layers/L*.md` 的结构：这一层解决什么问题 / 职责边界表 / 企业如何改动这一层 / 常见坑。
**职责边界表**必须写明闭环层**不做什么**（不侵入既有 17 层行为）。

- [ ] **Step 3: 写 `docs/GLOSSARY.md`（已产出，复核术语与代码一致）**

检查枚举值、状态名、分类名与代码逐字一致。

- [ ] **Step 4: 增补 README 与 secondary-development**

README 增一段闭环层简介与代码锚点链接；`secondary-development.md` 增补「如何接入一个新 Git 平台实现」。

- [ ] **Step 5: 提交**

```bash
git add docs README.md
git commit -m "docs(loop): add closure layer guide, ADR-0011/0012 and glossary"
```

---

## Task 9: 提交与推送

**Files:** 无（收尾）

- [ ] **Step 1: 跑全量测试**

Run: `mvn -B clean install`
Expected: PASS

- [ ] **Step 2: 确认 main 未被污染**

Run: `cd d:\myproject\agent-platform && git status --short`
Expected: 空输出

- [ ] **Step 3: 确认 CI 门禁可通过**

Run: `mvn -B verify -pl agent-platform-distribution -am`
Expected: PASS —— 制品可被 Maven 坐标解析

- [ ] **Step 4: 回写 openspec `tasks.md` 勾选**

把 `d:\myproject\openspec\changes\add-loop-multi-agent-closure\tasks.md` 中 T1–T9 的组标题行改为 `- [x]`。
**这一步不能省** —— 它是归档契约。

- [ ] **Step 5: 本地提交并推送**

GitHub 当前网络不通 —— 推送待网络恢复后执行：
```bash
git push -u origin feature/loop-multi-agent-closure
```

- [ ] **Step 6: 跑端到端归档自检**

Run: `node d:\myproject\.cursor\skills\spec-driven-flow-pro\scripts\verify-e2e.js add-loop-multi-agent-closure --json`
Expected: 全部 PASS（`tasks` 项此时也应通过）

---

## 变更影响（对既有代码）

| 影响的类 / 接口 | 变更类型 | 向后兼容 | 调用方需配合修改 |
|---|---|---|---|
| `pom.xml` | 新增两个 `<module>` | ✅ 不破坏 | 无 |
| `agent-platform-spi` | 新增 `spi/loop` 包 | ✅ 不破坏 | 无 |
| `agent-platform-core` | 新增 `core/capability/loop` 包 | ✅ 不破坏 | 无 |
| `agent-platform-adapter` | 新增 `adapter/loop` 包 | ✅ 不破坏 | 无 |
| `agent-platform-server/application.yml` | 新增端口配置项（可选） | ✅ 不破坏 | 无（不配置则闭环能力不装配） |
| `DefaultPortRegistry` | **不修改** —— 通过既有 `registerSupplier` 注册 | ✅ 不破坏 | 无 |
| 既有 17 层能力 | **不修改** | ✅ 不破坏 | 无 |

**旧代码能否与新代码共存**：能。闭环层是纯新增，未触及任何既有类的行为。

**唯一的全局影响**：根 `pom.xml` 新增模块会让 `mvn install` 的构建时间增加；`agent-platform-distribution` 的制品内容变化（多两个模块），但坐标解析不受影响。
