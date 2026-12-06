package io.github.itaudio.agentplatform.adapter.mindstate.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存态溯源适配器 —— 溯源端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 溯源映射丢失的代价是「判断无法回查证据」，
 * 而它不会让服务不可用 —— 因此降级是可接受的退路。
 *
 * <p><b>映射必须双向可查</b>：
 * 正向（状态 → 证据）回答「这条判断是从哪句话得出的」，
 * 反向（证据 → 状态）回答「这句原始对话支撑了哪些判断」。
 * 只做单向的映射，原始对话被删除后，
 * 依赖它的状态就会变成指向不存在事件的<b>悬空引用</b> ——
 * 而悬空引用是必然结果而不是意外。
 *
 * <p><b>幂等是契约要求，不是优化</b>：
 * 溯源登记发生在状态提炼流程里，天然可能重试。
 * 重复登记同一条关系不得产生重复条目，也不得因已存在而报错。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemoryProvenanceAdapter implements ProvenancePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_PROVENANCE_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = ProvenancePort.PORT_ID;

    /** 状态标识 → 该状态支撑它的证据标识集合（保持登记顺序）。 */
    private final Map<String, Set<String>> evidenceByState = new ConcurrentHashMap<>();

    /** 证据标识 → 依赖该证据的状态标识集合（保持登记顺序）。 */
    private final Map<String, Set<String>> statesByEvidence = new ConcurrentHashMap<>();

    @Override
    public void link(String stateId, String evidenceId) {
        String normalizedStateId = requireId(stateId, "状态标识");
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        evidenceByState
                .computeIfAbsent(normalizedStateId, ignored -> new LinkedHashSet<>())
                .add(normalizedEvidenceId);
        statesByEvidence
                .computeIfAbsent(normalizedEvidenceId, ignored -> new LinkedHashSet<>())
                .add(normalizedStateId);
    }

    @Override
    public void unlink(String evidenceId) {
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        Set<String> states = statesByEvidence.remove(normalizedEvidenceId);
        if (states == null) {
            // 证据本就无关联关系 —— 不得报错（契约要求幂等）。
            return;
        }
        for (String stateId : states) {
            Set<String> evidences = evidenceByState.get(stateId);
            if (evidences != null) {
                evidences.remove(normalizedEvidenceId);
                if (evidences.isEmpty()) {
                    evidenceByState.remove(stateId);
                }
            }
        }
    }

    @Override
    public List<String> evidenceIdsOf(String stateId) {
        String normalizedStateId = requireId(stateId, "状态标识");
        Set<String> evidences = evidenceByState.get(normalizedStateId);
        if (evidences == null) {
            return List.of();
        }
        synchronized (evidences) {
            return List.copyOf(new ArrayList<>(evidences));
        }
    }

    @Override
    public List<String> stateIdsOf(String evidenceId) {
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        Set<String> states = statesByEvidence.get(normalizedEvidenceId);
        if (states == null) {
            return List.of();
        }
        synchronized (states) {
            return List.copyOf(new ArrayList<>(states));
        }
    }

    /**
     * 校验并规范化标识。
     *
     * @param id          标识
     * @param description 标识的中文描述 —— 用于错误信息
     * @return 规范化后的标识
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    private static String requireId(String id, String description) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(description + "不能为空");
        }
        return id.trim();
    }
}
