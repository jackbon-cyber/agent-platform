package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口实现清单的守护测试 —— 保证清单不与真实实现脱节。
 *
 * <p><b>它防的是什么缺陷</b>：
 * 清单是「哪些实现可被装配」的<b>唯一来源</b>。
 * 若有人新增了一个实现却忘了登记清单，
 * 那个实现「代码存在、契约测试通过」，却<b>永远不会被装配到</b> ——
 * 而且没有任何测试会失败。
 * 这类缺陷最难发现：功能看起来都正常，只是那个新实现用不上。
 *
 * <p><b>为什么用反射扫描而非硬编码期望清单</b>：
 * 硬编码一份期望清单，需要在新增实现时同步改两个地方，
 * 而漏改的那个地方正是本测试要抓的漂移。
 * 反射扫描适配层所有带 {@code IMPLEMENTATION_ID} 的类，
 * 与清单做<b>双向</b>比对 ——
 * 清单多出来的（登记了但实现不存在）与实现多出来的（存在但没登记）都会被报出。
 */
class PortImplementationCatalogTest {

    /** 适配层实现类的包前缀 —— 扫描范围。 */
    private static final String ADAPTER_PACKAGE_PREFIX =
            "io.github.itaudio.agentplatform.adapter";

    /** 实现标识常量名 —— 反射扫描的判定依据。 */
    private static final String IMPLEMENTATION_ID_FIELD = "IMPLEMENTATION_ID";

    @Test
    @DisplayName("清单覆盖适配层全部已实现端口实现 —— 不存在「实现了却装不上」的实现")
    void catalogCoversEveryAdapterImplementation() {
        Set<String> adapterImplementationIds = scanAdapterImplementationIds();
        Set<String> catalogImplementationIds = new HashSet<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            catalogImplementationIds.add(descriptor.id());
        }

        List<String> missingFromCatalog = new ArrayList<>();
        for (String implementationId : adapterImplementationIds) {
            if (!catalogImplementationIds.contains(implementationId)) {
                missingFromCatalog.add(implementationId);
            }
        }

        assertThat(missingFromCatalog)
                .as("适配层存在实现却未登记进端口实现清单 —— "
                        + "该实现永远不会被装配期选中，且没有任何测试会失败")
                .isEmpty();
    }

    @Test
    @DisplayName("清单不登记不存在的实现 —— 不存在「登记了却找不到」的实现")
    void catalogHasNoPhantomImplementation() {
        Set<String> adapterImplementationIds = scanAdapterImplementationIds();
        List<String> phantom = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (!adapterImplementationIds.contains(descriptor.id())) {
                phantom.add(descriptor.id());
            }
        }

        assertThat(phantom)
                .as("清单登记了适配层不存在的实现 —— 该实现无法实例化")
                .isEmpty();
    }

    @Test
    @DisplayName("清单为每个实现提供了实例工厂 —— 登记的实现必须能产出实例")
    void everyImplementationHasAFactory() {
        Map<String, PortImplementationFactory> factories =
                PortImplementationCatalog.factories(() -> new MemoryScope("tenant", "owner"));

        List<String> missing = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (!factories.containsKey(descriptor.id())) {
                missing.add(descriptor.id());
            }
        }

        assertThat(missing)
                .as("端口实现缺少实例工厂 —— 登记的实现无法产出实例")
                .isEmpty();
    }

    @Test
    @DisplayName("降级实现的优先级严格大于同端口的非降级实现 —— 降级不得排在默认之前")
    void degradedImplementationsRankAfterNormalOnes() {
        Map<String, List<Integer>> normalPriorities = new java.util.HashMap<>();
        Map<String, List<Integer>> degradedPriorities = new java.util.HashMap<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            Map<String, List<Integer>> target =
                    descriptor.degradation() ? degradedPriorities : normalPriorities;
            target.computeIfAbsent(descriptor.portId(), portId -> new ArrayList<>())
                    .add(descriptor.priority());
        }

        for (Map.Entry<String, List<Integer>> entry : degradedPriorities.entrySet()) {
            List<Integer> normal = normalPriorities.get(entry.getKey());
            if (normal == null) {
                continue;
            }
            int lowestDegraded = entry.getValue().stream().mapToInt(Integer::intValue).min().orElseThrow();
            int highestNormal = normal.stream().mapToInt(Integer::intValue).max().orElseThrow();
            assertThat(lowestDegraded)
                    .as("端口 " + entry.getKey() + " 的降级实现优先级必须严格大于非降级实现")
                    .isGreaterThan(highestNormal);
        }
    }

    @Test
    @DisplayName("清单可被端口注册表完整登记 —— 登记过程不丢实现")
    void catalogRegistersIntoRegistryWithoutLoss() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            registry.register(descriptor);
        }

        PortRegistry portRegistry = registry;
        for (Map.Entry<String, List<String>> entry
                : PortImplementationCatalog.implementationsByPort().entrySet()) {
            List<PortImplementationDescriptor> actual = portRegistry.implementationsOf(entry.getKey());
            assertThat(actual)
                    .as("端口 " + entry.getKey() + " 的实现清单不匹配")
                    .hasSize(entry.getValue().size());
            for (String implementationId : entry.getValue()) {
                assertThat(actual)
                        .as("端口 " + entry.getKey() + " 缺少实现 " + implementationId)
                        .extracting(PortImplementationDescriptor::id)
                        .contains(implementationId);
            }
        }
    }

    @Test
    @DisplayName("实现标识全局唯一 —— 重复标识会让注册表拒绝其中一个")
    void implementationIdsAreGloballyUnique() {
        Set<String> seen = new HashSet<>();
        List<String> duplicates = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (!seen.add(descriptor.id())) {
                duplicates.add(descriptor.id());
            }
        }

        assertThat(duplicates)
                .as("实现标识重复 —— 注册表会拒绝后注册的那个")
                .isEmpty();
    }

    @Test
    @DisplayName("端口注册表按优先级排序候选实现 —— 降级排在默认之后")
    void registryOrdersCandidatesByPriority() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            registry.register(descriptor);
        }

        PortRegistry portRegistry = registry;
        for (String portId : PortImplementationCatalog.implementationsByPort().keySet()) {
            List<PortImplementationDescriptor> candidates = portRegistry.implementationsOf(portId);
            for (int index = 1; index < candidates.size(); index++) {
                assertThat(candidates.get(index).priority())
                        .as("端口 " + portId + " 的候选实现未按优先级排序")
                        .isGreaterThanOrEqualTo(candidates.get(index - 1).priority());
            }
        }
    }

    @Test
    @DisplayName("清单的实现全部通过了契约测试 —— 未验证的实现不得进生产清单")
    void everyCatalogImplementationPassedItsContract() {
        Set<String> verified = new HashSet<>();
        ContractVerificationCatalog.verified().values().forEach(verified::addAll);

        List<String> unverified = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            if (!verified.contains(descriptor.id())) {
                unverified.add(descriptor.id());
            }
        }

        assertThat(unverified)
                .as("清单收录了未通过契约测试的实现 —— 生产装配会选到一个契约未验证的实现")
                .isEmpty();
    }

    /**
     * 扫描适配层全部带实现标识的类。
     *
     * @return 实现标识集合
     */
    private static Set<String> scanAdapterImplementationIds() {
        Set<String> implementationIds = new HashSet<>();
        for (Class<?> candidate : AdapterClassScanner.scan(ADAPTER_PACKAGE_PREFIX)) {
            if (!AdapterClassScanner.isTopLevel(candidate)) {
                continue;
            }
            try {
                Object value = candidate.getField(IMPLEMENTATION_ID_FIELD).get(null);
                if (value instanceof String implementationId && !implementationId.isBlank()) {
                    implementationIds.add(implementationId);
                }
            } catch (NoSuchFieldException | IllegalAccessException ignored) {
                // 不是端口实现 —— 适配层还有沙箱、技能仓库等其它实现，不参与端口清单。
            }
        }
        return implementationIds;
    }
}
