package io.github.itaudio.agentplatform.spi.loop;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 证据包 —— 一次状态变化所携带的取证集合。
 *
 * <p><b>证据是准入条件，不是事后补录的材料</b>：
 * 缺证据则状态推不动。若证据可以事后补，缺证据就不阻塞任何流程，
 * 证据链会退化成「多填了几个字段」而已。
 *
 * <p><b>为什么「有字段」不等于「有内容」</b>：
 * 判定字段是否满足要求时，同时检查<b>键存在</b>与<b>值非空白</b>。
 * 只检查键存在的话，{@code failureStep: ""} 会被当作已取证，
 * 而它实际上什么都没说 —— 这类空壳证据会让准入机制形同虚设。
 *
 * <p><b>不可变</b>：{@link #with(String, String)} 返回新实例。
 * 证据包一旦采集就固化，避免「先造个空的，以后再填」这种用法。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class EvidenceBundle {

    /**
     * 证据字段。
     */
    private final Map<String, String> fields;

    /**
     * 采集方标识 —— 谁产出了这份证据。
     *
     * <p>用于事后判断证据的可信度与责任归属。
     */
    private final String collectedBy;

    /**
     * 采集时间。
     */
    private final Instant collectedAt;

    /**
     * 以指定采集方与时间构造证据包。
     *
     * @param collectedBy 采集方标识；不可为空白
     * @param collectedAt 采集时间；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public EvidenceBundle(String collectedBy, Instant collectedAt) {
        if (collectedBy == null || collectedBy.isBlank()) {
            throw new IllegalArgumentException("采集方标识不能为空");
        }
        if (collectedAt == null) {
            throw new IllegalArgumentException("采集时间不能为空");
        }
        this.collectedBy = collectedBy.trim();
        this.collectedAt = collectedAt;
        this.fields = Collections.emptyMap();
    }

    /**
     * 私有构造函数 —— 用于内部复制。
     *
     * @param fields      证据字段
     * @param collectedBy 采集方标识
     * @param collectedAt 采集时间
     */
    private EvidenceBundle(Map<String, String> fields, String collectedBy, Instant collectedAt) {
        this.fields = fields;
        this.collectedBy = collectedBy;
        this.collectedAt = collectedAt;
    }

    /**
     * 返回追加了指定字段后的证据包副本。
     *
     * @param key   字段名；不可为空白
     * @param value 字段值；不可为 {@code null}
     * @return 新的证据包实例；不可变
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public EvidenceBundle with(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("证据字段名不能为空");
        }
        if (value == null) {
            throw new IllegalArgumentException("证据字段值不能为 null");
        }
        Map<String, String> merged = new LinkedHashMap<>(fields);
        merged.put(key.trim(), value);
        return new EvidenceBundle(Collections.unmodifiableMap(merged), collectedBy, collectedAt);
    }

    /**
     * 返回追加了多个字段后的证据包副本。
     *
     * @param additions 待追加的字段；不可为 {@code null}
     * @return 新的证据包实例；不可变
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public EvidenceBundle withAll(Map<String, String> additions) {
        if (additions == null) {
            throw new IllegalArgumentException("待追加的证据字段不能为 null");
        }
        EvidenceBundle result = this;
        for (Map.Entry<String, String> entry : additions.entrySet()) {
            result = result.with(entry.getKey(), entry.getValue());
        }
        return result;
    }

    /**
     * 判断本证据包是否满足给定的必填字段清单。
     *
     * <p>判定标准：<b>键存在且值非空白</b>。空串与纯空白视为未提供。
     *
     * @param required 必填字段名清单；不可为 {@code null}
     * @return 全部满足时返回 {@code true}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public boolean satisfies(List<String> required) {
        if (required == null) {
            throw new IllegalArgumentException("必填字段清单不能为空");
        }
        for (String key : required) {
            String value = fields.get(key);
            if (value == null || value.isBlank()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 返回缺失的必填字段名 —— 键不存在或值为空白的都算缺失。
     *
     * <p>用于生成可定位的错误信息：调用方能直接知道<b>缺了哪几个</b>，
     * 而不只是知道「不满足」。
     *
     * @param required 必填字段名清单；不可为 {@code null}
     * @return 缺失字段名列表；无缺失时返回空列表
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public List<String> missingFields(List<String> required) {
        if (required == null) {
            throw new IllegalArgumentException("必填字段清单不能为空");
        }
        List<String> missing = new java.util.ArrayList<>();
        for (String key : required) {
            String value = fields.get(key);
            if (value == null || value.isBlank()) {
                missing.add(key);
            }
        }
        return List.copyOf(missing);
    }

    /**
     * 返回超出给定清单的多余字段名。
     *
     * <p>用于保证「证据集合与当前状态匹配」——
     * 拿 {@code DONE} 状态的证据去做 {@code TODO} 状态的准入，
     * 字段虽然齐全，但语义不对。
     *
     * @param required 该状态允许的字段清单；不可为 {@code null}
     * @return 多余字段名列表；无多余时返回空列表
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public List<String> extraFields(List<String> required) {
        if (required == null) {
            throw new IllegalArgumentException("字段清单不能为空");
        }
        List<String> extra = new java.util.ArrayList<>();
        for (String key : fields.keySet()) {
            if (!required.contains(key)) {
                extra.add(key);
            }
        }
        return List.copyOf(extra);
    }

    /**
     * 返回证据字段。
     *
     * @return 字段映射；不可变
     */
    public Map<String, String> fields() {
        return fields;
    }

    /**
     * 返回采集方标识。
     *
     * @return 采集方标识；不可为 {@code null}
     */
    public String collectedBy() {
        return collectedBy;
    }

    /**
     * 返回采集时间。
     *
     * @return 采集时间；不可为 {@code null}
     */
    public Instant collectedAt() {
        return collectedAt;
    }

    /**
     * 以指定采集方与当前时间构造证据包。
     *
     * @param collectedBy 采集方标识；不可为空白
     * @return 新的证据包实例
     * @throws IllegalArgumentException 采集方为空时抛出
     */
    public static EvidenceBundle of(String collectedBy) {
        return new EvidenceBundle(collectedBy, Instant.now());
    }

    /**
     * 以指定采集方与时间构造证据包。
     *
     * @param collectedBy 采集方标识；不可为空白
     * @param collectedAt 采集时间；不可为 {@code null}
     * @return 新的证据包实例
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static EvidenceBundle of(String collectedBy, Instant collectedAt) {
        return new EvidenceBundle(collectedBy, collectedAt);
    }
}
