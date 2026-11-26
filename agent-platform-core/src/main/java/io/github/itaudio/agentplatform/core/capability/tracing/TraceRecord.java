package io.github.itaudio.agentplatform.core.capability.tracing;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一条平台侧的链路记录。
 *
 * <p><b>定位</b>：它<b>不是</b>框架的 span。
 * 框架的 OTel 中间件负责产出带完整父子关系与 GenAI 属性的真实 span；
 * 本记录是平台侧<b>用于按会话回放</b>的投影 ——
 * 把「哪个会话、哪次运行、哪一层、带了什么属性」以可序列化、可落盘、
 * 可检索的形式固定下来，使运维能离线回放一次交互。
 *
 * <p><b>属性值类型</b>：只允许字符串、布尔、��数、列表与映射，
 * 便于 JSONL 序列化；嵌套结构由 {@link CredentialRedactor} 递归脱敏。
 */
public final class TraceRecord {

    /** 链路层级。 */
    public enum Kind {
        /** 智能体调用层级 —— 覆盖整次回复。 */
        AGENT_CALL,
        /** 模型调用层级 —— 覆盖每一次模型请求。 */
        MODEL_CALL,
        /** 工具执行层级 —— 覆盖每一次工具调用。 */
        TOOL_EXECUTION
    }

    /** 会话标识。 */
    private final String sessionId;

    /** 运行标识。 */
    private final String runId;

    /** 链路层级。 */
    private final Kind kind;

    /** 发生时刻。 */
    private final Instant timestamp;

    /** 链路属性。 */
    private final Map<String, Object> attributes;

    /**
     * 构造链路记录。
     *
     * @param sessionId  会话标识
     * @param runId      运行标识
     * @param kind       链路层级
     * @param timestamp  发生时刻
     * @param attributes 链路属性
     */
    private TraceRecord(
            String sessionId, String runId, Kind kind, Instant timestamp, Map<String, Object> attributes) {
        this.sessionId = sessionId;
        this.runId = runId;
        this.kind = kind;
        this.timestamp = timestamp;
        this.attributes = Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    /**
     * 返回会话标识。
     *
     * @return 会话标识
     */
    public String sessionId() {
        return sessionId;
    }

    /**
     * 返回运行标识。
     *
     * @return 运行标识
     */
    public String runId() {
        return runId;
    }

    /**
     * 返回链路层级。
     *
     * @return 链路层级
     */
    public Kind kind() {
        return kind;
    }

    /**
     * 返回发生时刻。
     *
     * @return 发生时刻
     */
    public Instant timestamp() {
        return timestamp;
    }

    /**
     * 返回链路属性。
     *
     * @return 不可修改的属性映射
     */
    public Map<String, Object> attributes() {
        return attributes;
    }

    /**
     * 返回新的构建器。
     *
     * @return 构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /** 链路记录的构建器。 */
    public static final class Builder {

        /** 会话标识。 */
        private String sessionId;

        /** 运行标识。 */
        private String runId;

        /** 链路层级。 */
        private Kind kind;

        /** 发生时刻。 */
        private Instant timestamp = Instant.now();

        /** 链路属性。 */
        private final Map<String, Object> attributes = new LinkedHashMap<>();

        /**
         * 设置会话标识。
         *
         * @param value 会话标识
         * @return 当前构建器
         */
        public Builder sessionId(String value) {
            this.sessionId = value;
            return this;
        }

        /**
         * 设置运行标识。
         *
         * @param value 运行标识
         * @return 当前构建器
         */
        public Builder runId(String value) {
            this.runId = value;
            return this;
        }

        /**
         * 设置链路层级。
         *
         * @param value 链路层级
         * @return 当前构建器
         */
        public Builder kind(Kind value) {
            this.kind = value;
            return this;
        }

        /**
         * 设置发生时刻。
         *
         * @param value 发生时刻
         * @return 当前构建器
         */
        public Builder timestamp(Instant value) {
            this.timestamp = value;
            return this;
        }

        /**
         * 追加一个链路属性。
         *
         * @param name  属性名
         * @param value 属性值
         * @return 当前构建器
         */
        public Builder attribute(String name, Object value) {
            if (name != null && !name.isBlank() && value != null) {
                this.attributes.put(name, value);
            }
            return this;
        }

        /**
         * 追加多个链路属性。
         *
         * @param values 属性映射
         * @return 当前构建器
         */
        public Builder attributes(Map<String, Object> values) {
            if (values != null) {
                values.forEach(this::attribute);
            }
            return this;
        }

        /**
         * 构建链路记录。
         *
         * @return 链路记录
         * @throws IllegalArgumentException 必填项缺失时抛出
         */
        public TraceRecord build() {
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("会话标识不能为空");
            }
            if (runId == null || runId.isBlank()) {
                throw new IllegalArgumentException("运行标识不能为空");
            }
            if (kind == null) {
                throw new IllegalArgumentException("链路层级不能为空");
            }
            return new TraceRecord(
                    sessionId,
                    runId,
                    kind,
                    timestamp == null ? Instant.now() : timestamp,
                    attributes);
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TraceRecord record)) {
            return false;
        }
        return Objects.equals(sessionId, record.sessionId)
                && Objects.equals(runId, record.runId)
                && kind == record.kind
                && Objects.equals(timestamp, record.timestamp)
                && Objects.equals(attributes, record.attributes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sessionId, runId, kind, timestamp, attributes);
    }

    @Override
    public String toString() {
        return "TraceRecord[sessionId=" + sessionId
                + ", runId=" + runId
                + ", kind=" + kind
                + ", attributes=" + attributes + "]";
    }
}
