# 二次开发指南

这份指南回答三个问题：

1. **怎么新增一个端口实现**（换厂商、接自有系统）
2. **怎么新增一个业务 Skill**
3. **怎么接入自有数据源**

每个步骤都带**可执行的验证命令** —— 复制粘贴就能确认这步做对了，而不是「应该可以了」。

> **只想「用上」平台，不需要读这份文档** —— 看 [接入手册](onboarding-guide.md) 即可。
> 这份文档面向的是要**改造平台**的人：写厂商适配器、加业务技能、接自有数据源。

---

## 零、动手前必读：三层分离

```
spi     ── 只放契约（接口 + 值对象 + 常量），零框架依赖
adapter ── 只放实现，**唯一**允许引用厂商 SDK 的地方
core    ── 只放装配与路由
```

依赖方向由 Maven Enforcer 在构建期强制：

```bash
# 验证 spi 层没有被厂商 SDK 污染（Enforcer + 字节码扫描双重守护）
mvn -pl agent-platform-spi test -Dtest=SpiPurityTest
```

**你在 `spi` 里写了一个 `import org.apache.kafka.clients.consumer.ConsumerRecord`，构建会直接失败。** 这是有意的 —— 契约层一旦被厂商 API 污染，「换实现不改业务代码」就失效了。

---

## 一、新增一个端口实现

以「给第 3 层消息队列加一个 Pulsar 实现」为例。

### 步骤 1：确认契约已经存在

```bash
# 查看 MessageBusPort 的契约
cat agent-platform-spi/src/main/java/io/github/itaudio/agent/platform/spi/message/MessageBusPort.java
```

**如果契约不存在**，先定义契约 —— 这一步不能跳。一个契约只定义一次，之后所有厂商实现都往里填。

契约设计三条铁律：

| 铁律 | 原因 |
|---|---|
| 签名里**不能出现厂商类型** | 否则换厂商要改契约 |
| 异常类型必须是**契约自己的** | 调用方需要区分「业务失败」与「技术故障」 |
| 必须声明 `capability()` | 装配期要判定兼容性（见 [ADR-0003](adr/ADR-0003-capability-probing.md)） |

### 步骤 2：写实现

在 `agent-platform-adapter` 下新建包，**按厂商命名**：

```
agent-platform-adapter/src/main/java/io/github/itaudio/agent/platform/adapter/message/pulsar/
├── PulsarMessageBusAdapter.java     # 生产实现
└── FallbackMessageBusAdapter.java   # 降级实现（若已有可复用）
```

生产实现必须做三件事：

```java
public final class PulsarMessageBusAdapter implements MessageBusPort {

    /** 实现标识 —— 唯一，注册时用它。 */
    public static final String IMPLEMENTATION_ID = "message.bus.pulsar";

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public void publish(MessageEnvelope envelope) {
        // 用 Pulsar SDK 发送
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                TRANSACTIONAL, "true",
                SUPPORTS_PARTITION_KEY, "true",
                SUPPORTS_EXPIRATION, "false"));
    }
}
```

**降级实现必须有**（除非这个端口的安全语义是 fail-close —— 那降级就是「拒绝」，见 [ADR-0002](adr/ADR-0002-degradation-must-be-visible.md)）。

**能力维度键名要用契约里的常量**（`DEGRADED` / `TRANSACTIONAL` / `SUPPORTS_PARTITION_KEY` / `SUPPORTS_EXPIRATION`），不要写字面量 —— 字面量一旦漂移（「transactional」写成「transaction」），装配期的兼容性判定就静默失效了。

### 步骤 3：登记到实现目录

平台的**实现目录**（`PortImplementationCatalog`，位于 `agent-platform-core`）
是全部端口实现的**唯一真源** —— 装配期只按目录里的条目供给实例。

新增实现要改三处：

```java
// ① 描述符：标识、所属端口、能力集、是否降级、优先级
PortImplementationDescriptor descriptor = new PortImplementationDescriptor(
        "message.bus.pulsar",
        MessageBusPort.PORT_ID,
        PortCapability.of(MessageBusPort.TRANSACTIONAL, "true"),
        false,        // 非降级实现
        25);          // 优先级：非降级实现用 10/20/30，降级实现用 900+

// ② 工厂：从部署参数造出实例
factory.put("message.bus.pulsar", parameters ->
        new PulsarMessageBusAdapter(parameters.get("url")));

// ③ 必需参数声明：装配期据此判定「参数配全了没有」
requiredParameters.put("message.bus.pulsar", List.of("url"));
```

**priority 必须大于同端口所有降级实现** —— 否则「装配期就退而求其次」会变成默认行为。
降级实现的优先级一律从 **900** 起步（非降级实现最高 30）。

> **参数按实现标识分桶**：`options` 的键是实现标识，
> 所以 `message.bus.pulsar.url` 天然归属于 pulsar 实现，
> 不会被别的实现的同名参数混淆。

### 步骤 4：写契约测试

**每个实现都要跑同一组契约测试** —— 这是本项目的核心约定。契约测试断言的是「实现之间的行为一致性」，不是「某个实现的行为」。

```java
class PulsarMessageBusContractTest {

    @ParameterizedTest
    @MethodSource("implementations")
    void 满足消息总线契约(MessageBusPort bus) {
        MessageBusContract.发布后消息可被消费(bus);
        MessageBusContract.消费不存在的订阅返回空(bus);
        MessageBusContract.关闭后发布抛出明确异常(bus);
    }

    static Stream<MessageBusPort> implementations() {
        return Stream.of(
                new PulsarMessageBusAdapter(testProperties()),
                new FallbackMessageBusAdapter());
    }
}
```

契约断言放在**独立的 `*Contract` 类**里（不是测试类里），这样生产实现与降级实现**共用同一份断言** —— 断言只有一份，就不会出现「两边各测各的，行为其实不一致」。

### 步骤 5：验证

```bash
# 编译 + 跑契约测试
mvn -pl agent-platform-adapter test -Dtest=PulsarMessageBusContractTest

# 确认 spi 层仍然干净（你的实现引入了 SDK，但不能泄漏到契约层）
mvn -pl agent-platform-spi test -Dtest=SpiPurityTest

# 全量回归
mvn test
```

### 步骤 6：让它可被配置选中

**部署配置**（推荐 —— 换环境连不同后端）：

```yaml
# application.yml
agent-platform:
  ports:
    message-bus:
      implementation: message.bus.pulsar
      options:
        message.bus.pulsar:
          url: ${PULSAR_URL}
```

**定义声明**（某个智能体特有选择）：

```yaml
# agent.yaml
integrations:
  - id: crm-primary
    type: mcp
    endpoint: https://mcp.example.com/crm
    ports:
      - portId: message.bus
        implementationId: message.bus.pulsar
        options:
          requiredCapability:
            transactional: "true"
```

选择优先级：**部署配置 > 定义声明 > 默认实现 > 降级实现**（见 [ADR-0004](adr/ADR-0004-config-driven-implementation-selection.md)）。

**关键**：调度代码里**不允许出现** `if ("pulsar".equals(...))` 这样的分支。加一种实现不应该让任何调度方法被修改。

### 步骤 7：确认装配结果

```java
PortResolution resolution = portResolver.resolve(
        "message.bus", List.of(), Map.of("message.bus", "message.bus.pulsar"));

assertThat(resolution.implementationId()).isEqualTo("message.bus.pulsar");
assertThat(resolution.degraded()).isFalse();
```

`PortResolution` 里的 `degraded` 与 `degradationReason` 是成对的 —— 降级为 `true` 时，原因必须非空（见 `PortResolution` 的契约约束）。`AssemblySnapshot` 会记录本次装配实际选了哪些实现 —— 排查「我明明配了怎么没用上」时先看它。

### 步骤 8：这个端口要接到哪个能力上？（能力侧桥接）

**不是每个端口都需要这一步** —— 只有挂得上智能体运行期能力的端口才需要。

判断口径：**这个端口的实现，运行期会被哪个能力调用？**

| 端口 | 能力侧落点 | 桥接方式 |
|---|---|---|
| `knowledge.retriever` | 知识检索后端注册表 | **契约桥接**（端口契约 ≠ 能力契约） |
| `memory.semantic` | 长期记忆存储注册表 | 直接绑定（端口契约继承自能力契约） |
| `orchestration.mcp` | MCP 工具调用器注册表 | 直接绑定 |
| `security.threat` | 技能安全扫描器注册表 | **契约桥接** |
| `model.provider` | 框架模型注册表 | 特殊路径（经 `ModelAssemblyWiring`） |

**其余 10 个端口在能力层没有落点** —— 它们供评测流程、部署编排、配置中心等
**非智能体运行期**路径使用。**这不是缺陷**：能力层的落点是
「智能体运行期会用到的那个注册表」，不是「所有注册表」。

#### 8.1 已有落点的端口：直接用现成的绑定器

如果你的端口已经在上面那张表里，**不需要写任何桥接代码** ——
`CapabilityPortBinderRegistry.createDefault()` 已经注册了对应的绑定器。

你只需要：把你的实现登记进端口注册表（步骤 3 已做），并在部署配置里点名它。

#### 8.2 新增落点：写一个绑定器

**为什么要写成「一个端口一个绑定器」而不是在装配类里加 `if`**：
加一种实现不应该让任何调度方法被修改（见 [架构约束 A3](adr/ADR-0007-layering-vs-deployment-unit.md)）。
新增端口时**不改 `DefaultCapabilityWiring`**，而是在绑定器注册表加一条记录。

```java
// agent-platform-core/.../capability/port/MyPortBinder.java
public final class MyPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 写进装配快照，供事后追溯「接到了哪里」。 */
    public static final String BINDING_TARGET = "我的能力侧注册表";

    @Override
    public String portId() {
        return MyPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        // 取值必须与实现标识同源，否则用户会写出一个永远匹配不上的值
        return PortImplementationIds.ofPort(MyPort.PORT_ID);
    }

    @Override
    public Optional<PortBindingResult> bind(
            PortResolution resolution, PortBindingContext context) {

        // ① 能力侧没有落点 → 返回空，不报错。
        //    能力侧是否装配某个能力由智能体定义决定，
        //    而端口是部署级的全局选择 —— 两者本就不必一一对应。
        Optional<MyRegistry> registry = context.registry(MyRegistry.class);
        if (registry.isEmpty()) {
            return Optional.empty();
        }

        // ② 取端口实例。供给失败返回空 —— 那属于「降级」范畴，
        //    由端口解析层负责记录降级事实，绑定层不重复判定。
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }

        // ③ 类型不符必须报错 —— 供给函数返回了错误类型的实例，
        //    那是部署侧的错误，让它在这里暴露而不是运行期才炸。
        if (!(instance.get() instanceof MyContract contract)) {
            throw new IllegalStateException(
                    "端口实现类型不符: " + resolution.implementationId());
        }

        // ④ 写进能力侧注册表。
        //    「部署级默认」这一槽位是中性表述的落点：
        //    能力配置里的封闭枚举写不进端口实现标识，
        //    端口选中的实现必须占据这个槽位才能真正生效。
        registry.get().registerDeploymentDefault(contract);

        // ⑤ 返回绑定结果 —— 装配快照据此记录「接到了哪里」。
        return Optional.of(PortBindingResult.of(
                resolution, MyCapability.CAPABILITY_ID, BINDING_TARGET));
    }
}
```

**注册它**（`CapabilityPortBinderRegistry.createDefault()`）：

```java
registry.registerBinder(new MyPortBinder());
```

**如果能力侧还没有落点**（即：能力侧根本没有对应的注册表）：
在 `DefaultCapabilityWiring` 里创建那个注册表，
并经 `CapabilitySideTargets.register(...)` 登记为落点 ——
绑定阶段靠它把实现接进能力。

```java
// DefaultCapabilityWiring：创建注册表并登记为落点
LongTermStoreRegistry storeRegistry = new LongTermStoreRegistry();
targets.register(storeRegistry);            // ← 落点登记，绑定阶段据此取用
```

> **落点登记是「按类型索引」的**：`CapabilitySideTargets` 用
> `Map<Class<?>, Object>` 持有落点，绑定器经
> `context.registry(MyRegistry.class)` 按类型取 ——
> 新增一个注册表时，本类只需新增一条登记，契约面不随注册表数量膨胀。
>
> **注意**：登记必须发生在**能力构造之前** ——
> 能力实例在构造时就按当时的注册表状态解析出生效后端，
> 落点登记晚于能力构造，绑定器拿到的就是空注册表。

#### 8.3 契约不一致时：写一个契约桥接

端口契约与能力契约**不是同一抽象**时（如同 `KnowledgeRetrieverPort` 与 `KnowledgeProvider`），
需要一层**契约桥接**：把端口实现适配成能力侧契约，再注册进去。

```java
// 桥接类：端口契约 → 能力侧契约
public final class MyPortCapabilityProvider implements KnowledgeProvider {

    /** 桥接后端标识前缀 —— 标识上就能区分「来自端口」与「能力侧原生」。 */
    public static final String BRIDGED_BACKEND_ID_PREFIX = "port:";

    private final MyPort delegate;

    @Override
    public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
        // 把能力侧的调用翻译成端口侧的查询对象
        MyQuery portQuery = MyQuery.of(knowledgeId, query, topK);
        return toDocuments(delegate.retrieve(portQuery));
    }

    // 端口不提供的能力，必须**明确拒绝**而不是悄悄丢弃 ——
    // 静默丢弃会让用户以为数据存进去了。
    @Override
    public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
        throw new KnowledgeProviderException(
                "该端口不提供入库能力（端口契约只有检索）；请改用支持入库的后端");
    }
}
```

**桥接的三条原则**：

1. **能力侧没有的能力要明确拒绝** —— 不能悄悄丢弃。
2. **不能编造数据** —— 端口不维护的集合返回空并说明原因，
   编造会让调用方以为「这些来源都已入库」，进而漏判重复入库。
3. **降级事实不重复判定** —— 可用性由装配期的端口解析负责，
   桥接再判一次会出现「装配期判定可用、运行期判定不可用」的自相矛盾状态。

#### 8.4 验证桥接真的生效了

**「配置选了 → 能力真的调到了」这条因果链的最后一环必须单独守**：
前三环任何一环断了，症状都是「检索结果为空」「记忆写不进去」——
这些症状**远离病因**，排查方向会被彻底引偏。

参考 `agent-platform-core/src/test/java/.../capability/port/CapabilityPortBridgeTest.java`
的写法 —— 用**计数型假实现**（记录被调用次数）断言「能力真的调到了它」：

```java
@Test
@DisplayName("桥接 端口选中的知识检索实现被能力真正调用")
void portSelectedRetrieverIsActuallyInvokedByTheCapability() {
    // ① 装配一个接了端口注册表与能力侧落点的注册表
    CapabilitySideTargets targets = new CapabilitySideTargets();
    DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(
            HarnessAgentBuilder::new, portRegistry, explicitConfig, null, targets);
    DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

    // ② 装配
    CapabilityAssembly assembly = registry.assemble(spec, context);

    // ③ 调能力，断言假实现被调到了
    RagCapability rag = capabilityOf(assembly, RagCapability.CAPABILITY_ID);
    rag.retrieve("kb-1", "检索词");
    assertThat(retriever.invocations()).isGreaterThan(0);
}
```

**注意**：断言必须用**同一次装配**的能力实例。
若断言时重新装配一次，拿到的会是另一次装配的产物 ——
那样断言的是「另一次装配」，不是「本次装配」。

#### 8.5 绑定结果会进装配快照（可追溯）

绑定不是「悄悄发生」的 —— 每一次成功的绑定都会产出一条
`PortBindingRecord`，经 `AssemblySnapshot.portBindings()` 落盘：

```json
{
  "portId": "knowledge.retriever",
  "implementationId": "knowledge.retriever.pgvector",
  "capabilityId": "rag.generic",
  "bindingTarget": "知识检索后端注册表",
  "degraded": false
}
```

| 字段 | 回答的问题 |
|---|---|
| `portId` / `implementationId` | 用了哪个实现 |
| `capabilityId` | 接到了哪个能力 |
| `bindingTarget` | 写进了哪个注册表 |
| `degraded` / `degradationReason` | 接上去的是不是降级实现 |

**`degraded=true` 是重要信号**：它意味着端口解析阶段已经判定
该实现不可用并切到了降级实现，绑定层把这个事实**原样传递**到快照 ——
绑定层不重复判定可用性，避免出现
「装配期判定可用、运行期判定不可用」的自相矛盾状态。

---

## 二、新增一个业务 Skill

Skill 是**平台提供给智能体调用的能力单元**，与端口的区别：端口是**技术能力**的边界，Skill 是**业务能力**的封装。

### 步骤 1：定义 Skill 元数据

```java
public final class RefundQuerySkill implements SkillExecutionPort {

    /** 技能复合标识 —— 唯一，与 SkillDescriptor.compositeId() 一致。 */
    public static final String SKILL_ID = "refund.query";

    @Override
    public SkillDescriptor resolve(String skillCompositeId) {
        return new SkillDescriptor(
                SKILL_ID,
                "查询订单退款明细",
                List.of("orderId"),             // 必填参数
                List.of("startDate", "endDate")); // 可选参数
    }

    @Override
    public SkillExecutionResult execute(SkillExecutionRequest request) {
        // 业务逻辑
    }
}
```

### 步骤 2：参数绑定走契约，不自己解析

```java
SkillDescriptor descriptor = skillExecutionPort.resolve(SKILL_ID);
SkillArgumentBinding binding = skillExecutionPort.bindArguments(SKILL_ID, args);
if (!binding.isComplete()) {
    // binding.missingArguments() 给出缺失的参数名清单 ——
    // 调用方据此向用户追问，而不是只得到一句「参数不对」。
    throw new SkillExecutionException(
            "技能 " + SKILL_ID + " 缺少必填参数: " + binding.missingArguments());
}
```

**不要在 Skill 里手写参数解析。** 参数绑定与校验是 `SkillExecutionPort` 的职责 —— 有了它，「参数缺失」在执行前就被拦下，而不是在业务代码深处抛 NPE。

注意 `resolve` 返回的 `SkillDescriptor` 与「加载出来的技能」**共享同一套标识**（`compositeId()`）—— 「按标识执行刚加载的那个技能」必须成立，否则加载与执行就变成了两条互不相认的路径。

### 步骤 3：注册并让智能体能发现它

在 `AgentSpec` 里声明：

```yaml
spec:
  capabilities:
    - skill.invoke
  tools:
    - toolId: refund.query
      policy: ALLOW
```

### 步骤 4：验证

```bash
mvn -pl agent-platform-adapter test -Dtest=SkillExecutionContractTest
```

契约测试会覆盖参数绑定、缺失参数、类型不匹配、超时等场景。

---

## 三、接入自有数据源

以「把自有的 MySQL 库存库接进第 10 层知识检索」为例。

### 步骤 1：判断它属于哪一层

| 你要接的东西 | 对应端口 | 落点 |
|---|---|---|
| 向量检索 | `KnowledgeRetrieverPort` | `adapter/knowledge/` |
| 知识索引 | `KnowledgeIndexerPort` | `adapter/knowledge/` |
| 语义记忆存储 | `SemanticMemoryStorePort` | `adapter/memory/` |
| 原始文档供给 | `KnowledgeProvider`（既有） | `adapter/knowledge/` |

**先判断层，再写代码。** 层判断错了，端口会选错 —— 而错误的端口意味着「语义层不认这个数据源」。

### 步骤 2：注意本体的作用

如果你的数据源要参与**取数**（而不只是被检索），它必须先在**本体**里登记：

- 实体映射：指向存在的表与字段
- 指标口径：绑定到具体的计算表达式
- 维度：值域可枚举或绑定来源表

**语义层是取数的唯一入口。** 绕过它直接写 SQL，就失去了口径唯一性与溯源能力 —— 而这两个正是这套架构的价值所在。

BI 本体的校验规则见 [ADR-0009](adr/ADR-0009-bi-ontology-validation.md)。

### 步骤 3：实现端口

```java
public final class MySqlKnowledgeRetrieverAdapter implements KnowledgeRetrieverPort {

    @Override
    public List<KnowledgeChunk> retrieve(KnowledgeQuery query) {
        // 用 MySQL 客户端查询
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                "vectorDimension", "768"));   // 必须如实声明
    }
}
```

**`vectorDimension` 必须如实声明。** 若你的实现不支持向量维度，写 `"0"` 或不声明 —— 装配期会据此判定兼容性（[ADR-0003](adr/ADR-0003-capability-probing.md)）。谎报会导致运行期才发现维度不匹配。

### 步骤 4：验证

```bash
mvn -pl agent-platform-adapter test -Dtest=KnowledgeRetrieverContractTest
```

契约测试对所有实现跑同一组断言 —— 包括降级实现。降级实现也必须满足契约，否则它就不是「更弱的同类」，而是「另一种东西」。

---

## 四、接入一个新的 Git 平台实现（闭环层的落点）

闭环的修复交付要落到某个 Git 平台。平台已有 Gitea 与 GitLab 两个实现，
接企业自研（Gerrit / CodeArts / 内网 GitLab）时**新写一个实现即可，闭环代码一行不改**。

### 步骤 1：确认契约

```bash
cat agent-platform-spi/src/main/java/io/github/itaudio/agentplatform/spi/loop/GitPlatformPort.java
```

契约只有三个动作，**没有 `merge`**：

| 动作 | 契约方法 | 说明 |
|---|---|---|
| 提单 | `openIssue(IssueRequest)` | 必须携带失败取证与失败分类 |
| 提交修复 | `submitFix(FixSubmission)` | 必须携带修复分支、修复提交与自测结果 |
| 触发构建 | `triggerBuild(String fixRef)` | 必须在提交修复之后发生 |

**为什么不给 `merge`**：合并是人工闸门。**不给能力，比给能力再加限制更可靠** ——
若端口提供 `merge`，AI 侧就可能调用它；不提供则越权在物理上不可能发生。
详见 [ADR-0012](adr/ADR-0012-git-platform-port-dual-adapter.md)。

### 步骤 2：写实现

```
agent-platform-adapter/src/main/java/io/github/itaudio/agentplatform/adapter/loop/git/
    YourGitAdapter.java
```

```java
public final class YourGitAdapter implements GitPlatformPort {

    /** 实现标识 —— 必须登记进 PortImplementationIds。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.LOOP_GIT_PLATFORM_GITEA;

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(PortCapability.DEGRADED, "false"));
    }

    @Override
    public String openIssue(IssueRequest request) {
        // 契约要求：取证与失败分类都要落到单据正文里。
        // 实现内部怎么组织正文由你决定，但内容不能丢。
        ...
    }
}
```

三条硬性要求：

| 要求 | 原因 |
|---|---|
| 异常类型用 `GitPlatformPort.GitPlatformException` | 调用方要区分「业务失败」与「技术故障」 |
| 签名里**不能出现厂商类型** | 否则换厂商要改契约 |
| `capability()` 如实声明 `DEGRADED` | 装配期要判定兼容性 |

### 步骤 3：登记实现标识

改三处：

1. `agent-platform-spec/.../PortImplementationIds.java` —— 加常量
   （如 `LOOP_GIT_PLATFORM_YOUR = "loop.git.platform.your"`），并在
   `implementationsByPort()` 里挂到 `loop.git.platform` 下；
2. `agent-platform-adapter/.../PortImplementationCatalog` —— 登记工厂；
3. `agent-platform-adapter/.../PortImplementationCatalog.requiredParameters()` ——
   声明该实现需要哪些配置参数。

> **实现标识必须登记** —— 守护测试 `PortIdentifierConsistencyTest` 会校验
> 「SPI 的每个 `PORT_ID` 在 `PortImplementationIds` 与 `ContractVerificationCatalog` 中有登记」。

### 步骤 4：写契约测试（复用同一套断言）

**不要新写一套断言** —— 已有共享契约套件：

```
agent-platform-adapter/src/test/java/io/github/itaudio/agentplatform/adapter/contract/GitPlatformContract.java
```

你的实现只需在测试类里注册进来：

```java
class YourGitAdapterContractTest {
    @Test
    void contractHolds() {
        new GitPlatformContract().verify(new YourGitAdapter(...));
    }
}
```

契约测试的价值在于**实现之间的一致性**（见本文「坑 4」）：
只测一个实现，它就退化成了这个实现的单元测试。

### 步骤 5：让它可被配置选中

```yaml
agent-platform:
  ports:
    loop-git-platform:
      implementation: loop.git.platform.your
      options:
        loop.git.platform.your:
          base-uri: ${YOUR_GIT_BASE_URI}
          api-key: ${YOUR_GIT_API_KEY}
```

装配期会核对所选实现**需要的参数是否齐备** ——
缺参数时报「参数缺失」而不是等到运行期才失败。

### 步骤 6：验证

```bash
mvn -pl agent-platform-adapter test -Dtest=YourGitAdapterContractTest
```

---

## 五、常见坑

### 坑 1：在契约接口的方法签名里用厂商类型

```java
// ❌ 错误：契约被污染，Enforcer 会拦，但更糟的是它让整个抽象失效
ConsumerRecords<String, byte[]> fetch(String topic);

// ✅ 正确：用 JDK 类型承载
Map<String, Object> fetch(String topic);
```

代价是牺牲了一点类型安全 —— 这是有意的交换，见 [ADR-0006](adr/ADR-0006-enforcer-vendor-ban.md)。

### 坑 2：降级实现只返回 null

降级不是「返回 null」，是「用更弱但仍然正确的手段达成同样的目的」。返回 null 的降级实现会让调用方的每个分支都要判空 —— 而这恰恰是降级本该替调用方消除的负担。

### 坑 3：能力声明不实

`capability()` 里不声明某项能力，不代表「不支持」，只代表「没说」—— 装配期无法据此判定。**如实声明，包括「我不支持」**。

### 坑 4：契约测试只测生产实现

契约测试的价值在于**实现之间的一致性**。只测一个实现，它就退化成了这个实现的单元测试，对「换厂商」这件事毫无保护作用。

### 坑 5：把「我要支持信创」写成待办

信创适配需要**真实环境验证**。详见 [known-limitations.md](known-limitations.md) 第一节与 [ADR-0010](adr/ADR-0010-xinchuang-abstract-only.md)。

---

## 六、常用验证命令速查

| 目的 | 命令 |
|---|---|
| 全量测试 | `mvn test` |
| 单模块测试 | `mvn -pl agent-platform-adapter test` |
| 契约层纯净度 | `mvn -pl agent-platform-spi test -Dtest=SpiPurityTest` |
| 厂商依赖禁令 | `mvn -pl agent-platform-spi verify` |
| 演示环境健康检查 | `pwsh -File agent-platform-bi/scripts/health-check.ps1` |
| 重置演示数据 | `pwsh -File agent-platform-bi/scripts/reset-demo-data.ps1` |
| 闭环端到端验证 | `pwsh -File agent-platform-loop-demo/scripts/verify-loop-closure.ps1` |
| 闭环缺陷复现用例 | `mvn -pl agent-platform-loop-demo test -Ploop-defect-repro` |

> 闭环端到端验证需要先起平台（`agent-platform.loop.enabled=true`）与被测应用，
> 详见 [docs/layers/L18-loop-closure.md](layers/L18-loop-closure.md)。
> 内存约束与降级跑法见
> [agent-platform-loop-demo/docs/memory-requirements.md](../agent-platform-loop-demo/docs/memory-requirements.md)。

---

## 七、读代码的顺序建议

第一次接触这个 codebase，建议按这个顺序读：

1. `agent-platform-spi/.../port/PortCapability.java` —— 能力模型，所有实现的自我描述方式
2. `agent-platform-spi/.../intent/IntentResolverPort.java` —— 一个写得好的端口长什么样（Javadoc 密度最高）
3. `agent-platform-core/.../port/DefaultPortRegistry.java` —— 装配规则，尤其是「降级实现必须排在最后」这条不变式
4. `agent-platform-adapter/.../intent/rule/RuleTableIntentResolver.java` —— 一个生产实现
5. `agent-platform-adapter/.../intent/fallback/FallbackIntentResolver.java` —— 对应的降级实现
6. `agent-platform-bi/.../query/SqlGenerator.java` —— 语义层如何约束 SQL 生成
7. `agent-platform-bi/.../query/ReadOnlyGuard.java` —— 护栏的实现思路
8. `agent-platform-spi/.../loop/LoopStateMachine.java` —— 为什么推进权必须是代码常量（[ADR-0011](adr/ADR-0011-loop-state-machine-in-code.md)）
