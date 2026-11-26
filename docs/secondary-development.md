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

## 四、常见坑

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

## 五、常用验证命令速查

| 目的 | 命令 |
|---|---|
| 全量测试 | `mvn test` |
| 单模块测试 | `mvn -pl agent-platform-adapter test` |
| 契约层纯净度 | `mvn -pl agent-platform-spi test -Dtest=SpiPurityTest` |
| 厂商依赖禁令 | `mvn -pl agent-platform-spi verify` |
| 演示环境健康检查 | `pwsh -File agent-platform-bi/scripts/health-check.ps1` |
| 重置演示数据 | `pwsh -File agent-platform-bi/scripts/reset-demo-data.ps1` |

---

## 六、读代码的顺序建议

第一次接触这个 codebase，建议按这个顺序读：

1. `agent-platform-spi/.../port/PortCapability.java` —— 能力模型，所有实现的自我描述方式
2. `agent-platform-spi/.../intent/IntentResolverPort.java` —— 一个写得好的端口长什么样（Javadoc 密度最高）
3. `agent-platform-core/.../port/DefaultPortRegistry.java` —— 装配规则，尤其是「降级实现必须排在最后」这条不变式
4. `agent-platform-adapter/.../intent/rule/RuleTableIntentResolver.java` —— 一个生产实现
5. `agent-platform-adapter/.../intent/fallback/FallbackIntentResolver.java` —— 对应的降级实现
6. `agent-platform-bi/.../query/SqlGenerator.java` —— 语义层如何约束 SQL 生成
7. `agent-platform-bi/.../query/ReadOnlyGuard.java` —— 护栏的实现思路
