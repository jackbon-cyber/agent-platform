package io.github.itaudio.agentplatform.adapter.mindstate.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存态心智状态适配器 —— 心智状态存储端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 心智状态层尤其需要它 —— 这一层承载的是「对某个人的推断」，
 * 外部存储不可用时若直接失败，整个对话的个性化能力随之消失。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}，
 * 并且<b>不声明</b>向量维度 ——
 * 本层根本不使用向量索引，谎报维度会让装配期的维度校验
 * 通过却与运行期行为相反。
 *
 * <p><b>作用域隔离的实现方式是「分容器」而不是「过滤」</b>：
 * 本实现按作用域分容器存放状态，
 * 读取时<b>只取当前作用域那一份</b> ——
 * 别的作用域的状态根本不在手边，越权在结构上不可能发生，
 * 而不是靠一条 {@code WHERE} 子句拦住。
 *
 * <p><b>幂等键是语义指纹，不是调用方给的标识</b>：
 * 状态的指纹是「维度 + 归一化取值」。
 * 提炼流程是幂等重试的常态 ——
 * 同一句判断被提炼两次必须只对应一份生效状态，
 * 否则「哪条才是当前的」无从判断。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemoryMindStateAdapter implements MindStatePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_MINDSTATE_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = MindStatePort.PORT_ID;

    /** 作用域 → 该作用域下当前活跃的状态。 */
    private final Map<MemoryScope, Map<String, MindStateRecord>> active = new ConcurrentHashMap<>();

    /** 作用域 → 该作用域下已归档的状态（覆盖前的旧取值）。 */
    private final Map<MemoryScope, Map<String, MindStateRecord>> archived = new ConcurrentHashMap<>();

    /** 作用域 → （语义指纹 → 状态标识）。 */
    private final Map<MemoryScope, Map<String, String>> fingerprintIndex = new ConcurrentHashMap<>();

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /**
     * 创建内存态心智状态适配器。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public InMemoryMindStateAdapter(ScopeResolver scopeResolver) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        this.scopeResolver = scopeResolver;
    }

    @Override
    public MindStateRecord upsert(MindStateRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("心智状态记录不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = activeFor(scope);
        Map<String, String> scopedFingerprints = fingerprintsFor(scope);

        String fingerprint = fingerprintOf(record.dimension(), record.value());
        String targetId = resolveTargetId(scopedActive, scopedFingerprints, record.id(), fingerprint);

        // 旧版本移入归档区 —— 归档不是删除：
        // 「当初为什么这么判断」必须仍可回查，否则纠正与审计都失去依据。
        MindStateRecord previous = scopedActive.remove(targetId);
        if (previous != null) {
            archiveFor(scope).put(targetId, previous);
        }

        MindStateRecord stored = new MindStateRecord(
                targetId,
                scope.tenantId(),
                scope.ownerKey(),
                record.dimension(),
                record.value(),
                record.confidence(),
                record.createdAt(),
                record.corrected());
        scopedActive.put(stored.id(), stored);
        scopedFingerprints.put(fingerprint, stored.id());
        return stored;
    }

    @Override
    public List<MindStateRecord> byDimension(String dimension) {
        // 维度标签必须经枚举解析 —— 未知标签要显式失败，
        // 而不是返回空列表冒充「该维度无记录」。
        MindStateDimension resolved = MindStateDimension.fromLabel(dimension);
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = active.get(scope);
        if (scopedActive == null) {
            return List.of();
        }
        List<MindStateRecord> matches = new ArrayList<>();
        synchronized (scopedActive) {
            for (MindStateRecord record : scopedActive.values()) {
                if (record.dimension().equals(resolved.label())) {
                    matches.add(record);
                }
            }
        }
        matches.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return List.copyOf(matches);
    }

    @Override
    public Optional<MindStateRecord> find(String id) {
        String normalizedId = requireId(id);
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = active.get(scope);
        if (scopedActive == null) {
            return Optional.empty();
        }
        synchronized (scopedActive) {
            return Optional.ofNullable(scopedActive.get(normalizedId));
        }
    }

    @Override
    public List<MindStateRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedArchive = archived.get(scope);
        if (scopedArchive == null) {
            return List.of();
        }
        List<MindStateRecord> records;
        synchronized (scopedArchive) {
            records = new ArrayList<>(scopedArchive.values());
        }
        records.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return List.copyOf(records.subList(0, Math.min(topK, records.size())));
    }

    @Override
    public boolean archive(String id) {
        String normalizedId = requireId(id);
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = activeFor(scope);
        MindStateRecord record;
        synchronized (scopedActive) {
            record = scopedActive.remove(normalizedId);
        }
        if (record == null) {
            return false;
        }
        archiveFor(scope).put(normalizedId, record);
        fingerprintsFor(scope).remove(fingerprintOf(record.dimension(), record.value()));
        return true;
    }

    @Override
    public boolean correct(String id, String correctedBy) {
        String normalizedId = requireId(id);
        if (correctedBy == null || correctedBy.isBlank()) {
            throw new IllegalArgumentException("纠正者标识不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = activeFor(scope);
        MindStateRecord corrected;
        synchronized (scopedActive) {
            MindStateRecord record = scopedActive.get(normalizedId);
            if (record == null) {
                return false;
            }
            corrected = new MindStateRecord(
                    record.id(),
                    record.tenantId(),
                    record.ownerKey(),
                    record.dimension(),
                    record.value(),
                    record.confidence(),
                    record.createdAt(),
                    true);
            scopedActive.put(normalizedId, corrected);
        }
        return corrected != null;
    }

    @Override
    public boolean deleteAll() {
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = activeFor(scope);
        int removed;
        synchronized (scopedActive) {
            removed = scopedActive.size();
            scopedActive.clear();
        }
        if (removed == 0) {
            return false;
        }
        fingerprintsFor(scope).clear();
        return true;
    }

    @Override
    public PortCapability capability() {
        // 降级实现不得声明向量维度 —— 本层不使用向量索引。
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTED_DIMENSION_COUNT, Integer.toString(MindStateDimension.values().length),
                SUPPORTS_CONFIDENCE_UPDATE, "true",
                SUPPORTS_EVIDENCE_RECOMPUTATION, "false"));
    }

    /**
     * 决定本次写入应当落到哪一条状态上。
     *
     * <p><b>为什么同指纹不同标识要合并成一条</b>：
     * 状态的幂等键是语义指纹（维度 + 归一化取值），不是调用方给的标识 ——
     * 提炼流程会重试，同一句判断被提炼两次若落成两条活跃状态，
     * 「哪条才是当前的」就无从判断。
     *
     * @param scopedActive    当前作用域的活跃状态
     * @param scopedFingerprints 当前作用域的指纹索引
     * @param requestedId    调用方给出的状态标识
     * @param fingerprint    本次写入的语义指纹
     * @return 应当写入的状态标识
     */
    private String resolveTargetId(
            Map<String, MindStateRecord> scopedActive,
            Map<String, String> scopedFingerprints,
            String requestedId,
            String fingerprint) {
        String normalizedId = requireId(requestedId);
        if (scopedActive.containsKey(normalizedId)) {
            return normalizedId;
        }
        String fingerprintHit = scopedFingerprints.get(fingerprint);
        if (fingerprintHit != null && scopedActive.containsKey(fingerprintHit)) {
            return fingerprintHit;
        }
        return normalizedId;
    }

    /**
     * 计算状态的语义指纹 —— 维度 + 归一化取值。
     *
     * <p><b>归一化规则</b>：去空白、转小写、折叠连续空白。
     * 少了折叠这一步，「近期 焦虑」与「近期焦虑」会落成两条状态 ——
     * 而它们在语义上是同一句判断。
     *
     * @param dimension 维度标签
     * @param value     状态取值
     * @return 语义指纹
     */
    private static String fingerprintOf(String dimension, String value) {
        return dimension + '\u0000' + normalize(value);
    }

    /**
     * 归一化状态取值 —— 去空白、转小写、折叠连续空白。
     *
     * @param value 原始取值
     * @return 归一化后的取值
     */
    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /**
     * 返回当前作用域的活跃状态容器（不存在时创建）。
     *
     * @param scope 当前作用域
     * @return 活跃状态容器
     */
    private Map<String, MindStateRecord> activeFor(MemoryScope scope) {
        return active.computeIfAbsent(scope, ignored -> new LinkedHashMap<>());
    }

    /**
     * 返回当前作用域的归档容器（不存在时创建）。
     *
     * @param scope 当前作用域
     * @return 归档容器
     */
    private Map<String, MindStateRecord> archiveFor(MemoryScope scope) {
        return archived.computeIfAbsent(scope, ignored -> new LinkedHashMap<>());
    }

    /**
     * 返回当前作用域的指纹索引（不存在时创建）。
     *
     * @param scope 当前作用域
     * @return 指纹索引
     */
    private Map<String, String> fingerprintsFor(MemoryScope scope) {
        return fingerprintIndex.computeIfAbsent(scope, ignored -> new LinkedHashMap<>());
    }

    /**
     * 校验并规范化状态标识。
     *
     * @param id 状态标识
     * @return 规范化后的标识
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("状态标识不能为空");
        }
        return id.trim();
    }
}
