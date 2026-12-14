package io.github.itaudio.agentplatform.spi.observability;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 脱敏策略 —— 可观测性的<b>第一约束</b>。
 *
 * <p><b>默认安全</b>：不经显式请求，提示词与入参永远不会以原文落盘。
 * 靠「记得脱敏」的规则一定会被绕过；只有默认不记录才是可审计的。
 *
 * <p><b>为什么同时遮蔽与哈希</b>：
 * <ul>
 *   <li>纯遮蔽：两条不同提示词变得完全一样，排障时无法区分；</li>
 *   <li>纯哈希：完全不可读，看不出大概是什么。</li>
 * </ul>
 * 因此敏感值用固定占位（不可还原），长文本保留首尾并附稳定哈希（可比对、不可还原）。
 */
public final class RedactionPolicy {

    /** 敏感字段名（小写，包含匹配）。 */
    private static final List<String> SENSITIVE_KEY_MARKERS = List.of(
            "password", "passwd", "secret", "token", "apikey", "api_key",
            "authorization", "credential", "cookie", "sessionkey");

    /** 需要按值遮蔽的模式：邮箱、手机号、Bearer 令牌。 */
    private static final List<Pattern> SENSITIVE_VALUE_PATTERNS = List.of(
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
            Pattern.compile("\\b1[3-9]\\d{9}\\b"),
            Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._-]+"));

    /**
     * JSON 形态里的敏感键值对：{@code "password":"hunter2"}。
     *
     * <p><b>为什么纯文本路径也必须认键名</b>：
     * 入参常以 JSON 文本保存（{@code ToolCallRecord.inputArgs} 就是字符串）。
     * 只按值形态遮蔽（邮箱、手机号）会漏掉 {@code "token":"..."} 这类字段 ——
     * 而它们的值看起来和普通字符串没有任何区别，认得出来的只有键名。
     */
    private static final Pattern JSON_SENSITIVE_FIELD = Pattern.compile(
            "\"([A-Za-z0-9_-]+)\"\\s*:\\s*\"([^\"]*)\"");

    /** 遮蔽后的占位。 */
    public static final String MASK = "[已遮蔽]";

    /** 保留的首尾字符数。 */
    private static final int HEAD_LENGTH = 24;

    /** 保留的尾部字符数。 */
    private static final int TAIL_LENGTH = 8;

    /** 是否记录原文（默认否）。 */
    private final boolean recordRaw;

    /**
     * 构造策略。
     *
     * @param recordRaw 是否记录原文；默认 {@code false}
     */
    public RedactionPolicy(boolean recordRaw) {
        this.recordRaw = recordRaw;
    }

    /**
     * 默认策略：脱敏。
     *
     * @return 默认策略
     */
    public static RedactionPolicy defaults() {
        return new RedactionPolicy(false);
    }

    /**
     * 显式记录原文的策略。
     *
     * <p><b>它有泄露风险</b>：只在排障且数据已被授权时使用，
     * 且输出必须带 {@link #RAW_MARKER} 标记。
     *
     * @return 原文策略
     */
    public static RedactionPolicy recordingRaw() {
        return new RedactionPolicy(true);
    }

    /** 原文记录时必须出现的标记。 */
    public static final String RAW_MARKER = "[原文]";

    /**
     * 是否记录原文。
     *
     * @return 记录原文返回 {@code true}
     */
    public boolean recordsRaw() {
        return recordRaw;
    }

    /**
     * 处理一段文本（提示词、输出等）。
     *
     * @param text 原文；可为 {@code null}
     * @return 可落盘的文本
     */
    public String forText(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        String masked = maskSensitiveValues(text);
        if (recordRaw) {
            return RAW_MARKER + masked;
        }
        return compress(masked);
    }

    /**
     * 处理结构化入参：敏感字段整体遮蔽，其余字段按文本规则处理。
     *
     * @param arguments 字段 → 值
     * @return 可落盘的字段映射
     */
    public Map<String, String> forArguments(Map<String, String> arguments) {
        if (arguments == null) {
            return Map.of();
        }
        Map<String, String> redacted = new LinkedHashMap<>();
        arguments.forEach((key, value) -> {
            if (isSensitiveKey(key)) {
                // 敏感字段整体遮蔽：连首尾也不保留。
                redacted.put(key, MASK);
            } else {
                redacted.put(key, forText(value));
            }
        });
        return Map.copyOf(redacted);
    }

    /**
     * 判断字段名是否敏感。
     *
     * @param key 字段名
     * @return 敏感返回 {@code true}
     */
    public static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replace("-", "");
        return SENSITIVE_KEY_MARKERS.stream().anyMatch(normalized::contains);
    }

    /**
     * 遮蔽文本中的敏感值。
     *
     * @param text 文本
     * @return 遮蔽后的文本
     */
    private static String maskSensitiveValues(String text) {
        String masked = maskJsonSensitiveFields(text);
        for (Pattern pattern : SENSITIVE_VALUE_PATTERNS) {
            masked = pattern.matcher(masked).replaceAll(MASK);
        }
        return masked;
    }

    /**
     * 遮蔽 JSON 文本里敏感键对应的值。
     *
     * <p>只替换<b>值</b>，键名保留 —— 排障时需要知道「哪个字段被遮蔽了」。
     *
     * @param text 文本
     * @return 遮蔽后的文本
     */
    private static String maskJsonSensitiveFields(String text) {
        java.util.regex.Matcher matcher = JSON_SENSITIVE_FIELD.matcher(text);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = isSensitiveKey(key)
                    ? matcher.group(0).replace(matcher.group(2), MASK)
                    // 非敏感字段原样保留：quoteReplacement 防止值里的 $ 被当成分组引用。
                    : java.util.regex.Matcher.quoteReplacement(matcher.group(0));
            matcher.appendReplacement(builder, replacement);
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    /**
     * 压缩长文本：保留首尾 + 稳定哈希。
     *
     * <p><b>不可还原</b>：中间部分被丢弃，哈希是单向的。
     *
     * @param text 文本
     * @return 压缩结果
     */
    private static String compress(String text) {
        String digest = sha256(text);
        if (text.length() <= HEAD_LENGTH + TAIL_LENGTH) {
            return text + "…#" + digest;
        }
        return text.substring(0, HEAD_LENGTH) + "…"
                + text.substring(text.length() - TAIL_LENGTH) + "#" + digest;
    }

    /**
     * 计算稳定摘要。
     *
     * @param text 文本
     * @return 十六进制摘要（前 16 位）
     */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 是 JDK 必须提供的算法：走到这里说明运行环境被破坏。
            throw new IllegalStateException("运行环境缺少 SHA-256", impossible);
        }
    }
}
