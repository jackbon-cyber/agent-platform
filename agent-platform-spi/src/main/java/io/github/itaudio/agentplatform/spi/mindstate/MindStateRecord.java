package io.github.itaudio.agentplatform.spi.mindstate;

import java.time.Instant;

/**
 * 一条<b>心智状态</b> —— 系统对某个主体当下状态的推断判断。
 *
 * <p><b>它与证据是两种东西</b>：
 * 情景记忆承载的是<b>发生过的事</b>（原始对话、客观事件），不可变；
 * 心智状态承载的是<b>推断出的判断</b>（这个人此刻是什么情绪、什么偏好），
 * 可错、可纠正、可归档。
 * 两者分处不同存储 —— 因为「判断错了」只需改判断，
 * 而「判断错了」若与证据混存，就逼着人去动原始记录，
 * 那正是「判断与证据分离」要避免的后果。
 *
 * <p><b>归属信息是记录的一部分，不是查询参数</b>：
 * {@code tenantId} 与 {@code ownerKey} 随记录一同持久化，
 * 存储层据此在每次检索时强制过滤。
 * 心智状态是<b>隐私敏感</b>的（它记录的是对某个人的判断），
 * 归属一旦可以被调用方随手指定，越权就只靠「没人传错」保护。
 *
 * <p><b>为什么置信度用 {@code double}</b>：
 * 置信度是 0 到 1 之间的<b>估计量</b>而非金额，
 * 与既有的 {@code MemoryRecord.weight} 保持同一精度口径。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param id        状态标识；不可为空白
 * @param tenantId  租户标识；空白时回落为 {@link #DEFAULT_TENANT_ID}
 * @param ownerKey  归属主体标识；空白时回落为 {@link #DEFAULT_OWNER_KEY}
 * @param dimension 状态维度标签；不可为空白
 * @param value     状态取值；不可为空白
 * @param confidence 置信度，取值区间 {@code [0.0, 1.0]}
 * @param createdAt 发生时间；不可为 {@code null}
 * @param corrected 是否已被用户纠正
 */
public record MindStateRecord(
        String id,
        String tenantId,
        String ownerKey,
        String dimension,
        String value,
        double confidence,
        Instant createdAt,
        boolean corrected) {

    /** 归属缺省租户标识 —— 作用域未指定时使用。 */
    public static final String DEFAULT_TENANT_ID = "default";

    /** 归属缺省主体标识 —— 作用域未指定时使用。 */
    public static final String DEFAULT_OWNER_KEY = "default";

    /** 置信度下界。 */
    private static final double MIN_CONFIDENCE = 0.0d;

    /** 置信度上界。 */
    private static final double MAX_CONFIDENCE = 1.0d;

    /**
     * 规范化构造：校验必填字段，归属回落，置信度区间受约束。
     *
     * <p><b>为什么归属缺失时回落而不是拒绝</b>：
     * 状态提炼是一个<b>离线</b>环节，它的入参未必总是带着完整作用域；
     * 而拒绝会让整个提炼批次失败。
     * 回落为明确的缺省值（而非 {@code null}），
     * 是为了让「这条状态落在了缺省作用域」成为一件<b>可审计的事实</b>，
     * 而不是一条需要下游猜测的空洞记录。
     *
     * <p><b>为什么置信度要在构造期卡区间</b>：
     * 置信度低于 0 或高于 1 的状态一旦入库，
     * 后续的「取最高置信度」排序就会把它排到最前 ——
     * 错误的置信度会被<b>放大</b>成错误的判断，
     * 而它来自一次手滑或一次模型输出的越界值。
     *
     * @throws IllegalArgumentException 标识 / 维度 / 取值为空白，
     *         或置信度落在 {@code [0.0, 1.0]} 之外时抛出
     */
    public MindStateRecord {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("状态标识不能为空");
        }
        if (dimension == null || dimension.isBlank()) {
            throw new IllegalArgumentException("状态维度不能为空");
        }
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("状态取值不能为空");
        }
        if (Double.isNaN(confidence) || confidence < MIN_CONFIDENCE || confidence > MAX_CONFIDENCE) {
            throw new IllegalArgumentException("置信度必须为 0 到 1 之间的数值，实际为: " + confidence);
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("发生时间不能为空");
        }
        id = id.trim();
        dimension = dimension.trim();
        value = value.trim();
        tenantId = normalizeScopePart(tenantId, DEFAULT_TENANT_ID);
        ownerKey = normalizeScopePart(ownerKey, DEFAULT_OWNER_KEY);
    }

    /**
     * 规范化作用域分量：空白时回落为缺省值。
     *
     * @param raw        原始分量；可为 {@code null}
     * @param fallback   缺省值
     * @return 规范化后的分量
     */
    private static String normalizeScopePart(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return raw.trim();
    }
}
