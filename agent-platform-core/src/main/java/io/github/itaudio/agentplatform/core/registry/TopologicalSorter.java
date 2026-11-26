package io.github.itaudio.agentplatform.core.registry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 能力依赖拓扑排序器。
 *
 * <p>排序结果 SHALL 是<b>确定性</b>的：
 * <ul>
 *   <li>被依赖的能力先于依赖它的能力；</li>
 *   <li>互不依赖的能力按注册顺序排列 —— 注册顺序由
 *       {@code registrationOrder} 参数给出；</li>
 *   <li>对同一份输入重复排序，结果完全一致。</li>
 * </ul>
 *
 * <p>实现以 {@link LinkedHashMap} / {@link LinkedHashSet} 保持插入序，
 * 使"平局时选谁"这一步由容器语义而非散列语义决定 ——
 * 散列顺序会随键集合变化而漂移，那将让装配顺序不可复现。
 */
public final class TopologicalSorter {

    private TopologicalSorter() {
    }

    /**
     * 按依赖关系排序能力标识。
     *
     * <p>算法为 Kahn 算法的稳定变体：每轮从"入度为零"的候选集中，
     * 按注册顺序选出第一个取出 —— 由此，任意两个互不依赖的节点之间，
     * 相对先后由注册顺序决定，而非由哈希顺序决定。
     *
     * <p><b>集合外的依赖被忽略</b>：若某能力依赖的能力标识不在待排序集合内，
     * 该依赖不在本排序器的职责范围内（由调用方的缺失依赖检测负责），
     * 排序器不应因此误报"存在环"。环只在集合内的依赖构成闭环时才成立。
     *
     * @param capabilityIds 待排序的能力标识
     * @param requiresOf 能力标识 → 其依赖的能力标识集合
     * @param registrationOrder 注册顺序，用于在多个可选节点间打破平局
     * @return 排序后的能力标识
     * @throws IllegalArgumentException 依赖关系存在环时抛出
     */
    public static List<String> sort(
            List<String> capabilityIds,
            Function<String, Set<String>> requiresOf,
            List<String> registrationOrder) {

        Set<String> nodeSet = new LinkedHashSet<>(capabilityIds);
        Map<String, Set<String>> pending = new LinkedHashMap<>();
        for (String capabilityId : capabilityIds) {
            Set<String> dependencies = requiresOf.apply(capabilityId);
            if (dependencies == null) {
                pending.put(capabilityId, new LinkedHashSet<>());
                continue;
            }
            // 只保留集合内的依赖 —— 集合外的依赖交由缺失依赖检测处理
            Set<String> internalDependencies = new LinkedHashSet<>();
            for (String dependency : dependencies) {
                if (nodeSet.contains(dependency)) {
                    internalDependencies.add(dependency);
                }
            }
            pending.put(capabilityId, internalDependencies);
        }

        // 注册顺序 → 序号，用于平局时择优
        Map<String, Integer> registrationIndex = new LinkedHashMap<>();
        int index = 0;
        for (String capabilityId : registrationOrder) {
            registrationIndex.putIfAbsent(capabilityId, index++);
        }
        // 未出现在注册顺序中的能力排在已注册者之后，保持输入顺序兜底
        for (String capabilityId : capabilityIds) {
            registrationIndex.putIfAbsent(capabilityId, index++);
        }

        List<String> sorted = new ArrayList<>(capabilityIds.size());
        while (!pending.isEmpty()) {
            String next = selectNext(pending, registrationIndex);
            if (next == null) {
                throw new IllegalArgumentException("能力依赖关系存在环，无法确定装配顺序: " + pending.keySet());
            }
            sorted.add(next);
            pending.remove(next);
            for (Set<String> dependencies : pending.values()) {
                dependencies.remove(next);
            }
        }
        return List.copyOf(sorted);
    }

    /**
     * 从待排序集合中选出下一个应当装配的能力。
     *
     * <p>候选为"依赖已全部就位"的节点；多个候选时取注册序号最小者。
     *
     * @param pending 待排序的依赖关系
     * @param registrationIndex 注册序号
     * @return 下一个能力标识；无候选时返回 {@code null}（存在环）
     */
    private static String selectNext(
            Map<String, Set<String>> pending,
            Map<String, Integer> registrationIndex) {

        String best = null;
        int bestIndex = Integer.MAX_VALUE;
        for (Map.Entry<String, Set<String>> entry : pending.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                continue;
            }
            int currentIndex = registrationIndex.getOrDefault(entry.getKey(), Integer.MAX_VALUE);
            if (currentIndex < bestIndex) {
                best = entry.getKey();
                bestIndex = currentIndex;
            }
        }
        return best;
    }
}
