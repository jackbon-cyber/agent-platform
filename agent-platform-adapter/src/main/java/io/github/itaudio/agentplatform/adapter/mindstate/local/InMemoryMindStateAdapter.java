package io.github.itaudio.agentplatform.adapter.mindstate.local;

import io.github.itaudio.agentplatform.adapter.mindstate.MindStateFingerprint;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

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

    /**
     * 作用域 → 该作用域下已归档的状态（覆盖前的旧取值）。
     *
     * <p><b>为什么以物理行标识为键</b>：同一逻辑标识可以被覆写<b>多次</b>，
     * 每次覆写都留下一份归档版本 —— 而 PostgreSQL 侧这些版本<b>各占一行</b>，
     * 全部保留。若以逻辑标识为键，后一次归档会<b>覆盖</b>前一次归档的取值，
     * 于是「这个判断历史上被改过几次、每次改成什么」在内存侧<b>回答不了</b>，
     * 而在生产侧回答得了 —— 两个实现的归档历史<b>不一致</b>，
     * 契约套件却看不出差别，因为两边都「有归档记录」。
     */
    private final Map<MemoryScope, Map<String, MindStateRecord>> archivedByRowId = new ConcurrentHashMap<>();

    /** 归档物理行标识的序号 —— 保证同一作用域内不重复。 */
    private final Map<MemoryScope, AtomicLong> archivedRowIds = new ConcurrentHashMap<>();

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

        String fingerprint = MindStateFingerprint.of(record.dimension(), record.value());
        String targetId = resolveTargetId(scopedActive, scopedFingerprints, record.id(), fingerprint);

        // 旧版本移入归档区 —— 归档不是删除：
        // 「当初为什么这么判断」必须仍可回查，否则纠正与审计都失去依据。
        MindStateRecord previous = scopedActive.remove(targetId);
        if (previous != null) {
            archiveVersion(scope, previous);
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

    /**
     * 按标识读取心智状态 —— <b>活跃版本优先</b>，活跃不存在时回落到归档版本。
     *
     * <p><b>为什么归档版本也要能被按标识读到</b>：
     * 归档是「覆盖加归档」更新策略的另一半 ——
     * 若旧取值只能靠 {@link #archived(int)} 整批捞出，
     * 那么「这条状态当初是什么」这个问题就<b>答不了</b>，
     * 而它恰恰是纠正与审计要问的问题。
     * 因此按标识查找时，活跃版本优先，活跃不存在则给出归档版本。
     *
     * @param id 状态标识
     * @return 状态；活跃不存在时给出最近的归档版本；两者都没有时返回空
     */
    @Override
    public Optional<MindStateRecord> find(String id) {
        String normalizedId = requireId(id);
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedActive = active.get(scope);
        if (scopedActive != null) {
            synchronized (scopedActive) {
                MindStateRecord record = scopedActive.get(normalizedId);
                if (record != null) {
                    return Optional.of(record);
                }
            }
        }
        return findArchivedVersion(scope, normalizedId);
    }

    /**
     * 在归档区里查找某个逻辑标识的<b>最近</b>归档版本。
     *
     * <p><b>为什么取最近的那一份</b>：
     * 一个逻辑标识可能有多份归档版本（每次覆写留一份），
     * 而「上一次它是什么」问的是<b>最近</b>的那次历史取值 ——
     * 更早的版本是更早的历史，不属于这个问题的答案。
     *
     * @param scope         当前作用域
     * @param normalizedId  已规范化的状态标识
     * @return 最近的归档版本；没有时返回空
     */
    private Optional<MindStateRecord> findArchivedVersion(MemoryScope scope, String normalizedId) {
        Map<String, MindStateRecord> scopedArchive = archivedByRowId.get(scope);
        if (scopedArchive == null) {
            return Optional.empty();
        }
        List<MindStateRecord> candidates;
        synchronized (scopedArchive) {
            candidates = new ArrayList<>();
            for (MindStateRecord record : scopedArchive.values()) {
                if (record.id().equals(normalizedId)) {
                    candidates.add(record);
                }
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        candidates.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return Optional.of(candidates.get(0));
    }

    @Override
    public List<MindStateRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MindStateRecord> scopedArchive = archivedByRowId.get(scope);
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
        archiveVersion(scope, record);
        fingerprintsFor(scope).remove(MindStateFingerprint.of(record.dimension(), record.value()));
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
        // 归档版本也必须一并删除 ——
        // 「删除用户数据不留残留」要求的是该作用域下<b>全部</b>状态消失，
        // 归档版本同样承载着关于这个人的推断，留着它等于没删。
        Map<String, MindStateRecord> scopedArchive = archivedByRowId.get(scope);
        int archivedRemoved = 0;
        if (scopedArchive != null) {
            synchronized (scopedArchive) {
                archivedRemoved = scopedArchive.size();
                scopedArchive.clear();
            }
        }
        if (removed == 0 && archivedRemoved == 0) {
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
     * <p><b>为什么以物理行标识为键</b>：
     * 同一逻辑标识的多个归档版本必须<b>并存</b> ——
     * 每次覆写都留下一份历史，而历史正是「当初为什么这么判断」的答案。
     * 以逻辑标识为键会让后一次归档覆盖前一次，
     * 于是「这个判断被改过几次」在内存侧就<b>丢掉了</b>。
     *
     * @param scope 当前作用域
     * @return 归档容器
     */
    private Map<String, MindStateRecord> archiveFor(MemoryScope scope) {
        return archivedByRowId.computeIfAbsent(scope, ignored -> new LinkedHashMap<>());
    }

    /**
     * 把一条状态记入归档区。
     *
     * <p><b>为什么归档版本不共用逻辑标识</b>：
     * 归档区里同一逻辑标识可能有多份版本（每次覆写留一份），
     * 因此每份归档版本都<b>分配一个物理行标识</b> ——
     * 与 PostgreSQL 侧「归档版本各占一行」的形态对齐。
     *
     * @param scope  当前作用域
     * @param record 被归档的状态
     */
    private void archiveVersion(MemoryScope scope, MindStateRecord record) {
        long sequence = archivedRowIds
                .computeIfAbsent(scope, ignored -> new AtomicLong())
                .incrementAndGet();
        archiveFor(scope).put("archived-" + sequence, record);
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
