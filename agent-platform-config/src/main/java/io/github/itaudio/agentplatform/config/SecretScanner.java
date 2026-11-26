package io.github.itaudio.agentplatform.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 凭据明文扫描器 —— 确认产出文件里没有任何密钥明文。
 *
 * <p><b>为什么需要自动化守护</b>：
 * 「配置向导产出的文件不含任何密钥明文」是一条 SHALL 条款。
 * 靠人眼看配置 JSON 是靠不住的 ——
 * 一次「顺手把 token 也填进去」就能把凭据带进代码仓库。
 * 因此本扫描器把这条条款变成<b>可执行的检查</b>：
 * 扫描产出文件，一旦发现疑似明文密钥即列出并让调用方失败。
 *
 * <p><b>判定规则</b>（宁��误报、绝不漏报）：
 * <ol>
 *   <li>键名命中<b>凭据关键词</b>（{@code token} / {@code password} / {@code secret} /
 *       {@code apiKey} / {@code accessKey} / {@code credential} 等），
 *       <b>且</b>其取值看起来<b>像</b>凭据（长度 ≥ 8 且不是环境变量名形态）→ 判为明文；</li>
 *   <li>取值本身命中<b>已知凭据形态</b>（如 {@code sk-} / {@code ghp_} / {@code AKIA} 前缀，
 *       或 {@code Bearer } 头）→ 无条件判为明文。</li>
 * </ol>
 *
 * <p><b>豁免</b>：{@code *Env} / {@code *EnvVar} / {@code *Environment} / {@code serverId}
 * 这类<b>引用型</b>键不在关键词命中之列 ——
 * 它们承载的是<b>环境变量名</b>与<b>serverId</b>，正是本契约允许的内容。
 *
 * <p><b>为什么规则 1 需要「像凭据」这一额外条件</b>：
 * 若只看键名，那么 {@code tokenEnv: "AGENT_PLATFORM_TOKEN"} 会被误判 ——
 * 而它恰恰是本契约<b>要求</b>承载的内容。误报会让守护失去可信度，
 * 于是真阳性也被一起忽略。
 */
public final class SecretScanner {

    /**
     * 凭据关键词（键名归一化后<b>包含</b>即命中）。
     *
     * <p>用<b>包含</b>而非精确匹配 —— 与 {@code CredentialRedactor} 的口径一致：
     * {@code innerToken} / {@code x-api-key} / {@code dbPassword} 都是真实泄露形态。
     */
    private static final List<String> SECRET_KEYWORDS = List.of(
            "token",
            "password",
            "passwd",
            "secret",
            "apikey",
            "accesskey",
            "privatekey",
            "credential");

    /**
     * 引用型键名后缀 —— 承载的是<b>环境变量名</b>或<b>serverId</b>，不是凭据本身。
     */
    private static final List<String> REFERENCE_KEY_SUFFIXES = List.of(
            "env", "envvar", "environment", "serverid");

    /**
     * 已知凭据形态前缀 —— 命中即判定为明文，无需再看键名。
     */
    private static final List<String> SECRET_VALUE_PREFIXES = List.of(
            "sk-", "sk_", "ghp_", "gho_", "ghu_", "github_pat_", "akia", "xoxb-", "xoxp-",
            "eyj", "-----begin");

    /** 明文密钥的最小长度 —— 短于此的取值不足以构成密钥。 */
    private static final int MIN_SECRET_LENGTH = 8;

    private SecretScanner() {
    }

    /**
     * 扫描一段文本，返回其中的疑似明文密钥。
     *
     * <p><b>实现两条判定规则</b>：
     * <ol>
     *   <li><b>键名规则</b> —— 文本中形如 {@code key: value} / {@code key=value} 的赋值，
     *       若键名命中凭据关键词（{@link #isSecretKey(String)}）且取值
     *       {@link #looksLikePlaintextSecret(String) 像凭据}，判为明文；</li>
     *   <li><b>取值形态规则</b> —— 取值本身命中已知凭据形态前缀或 {@code Bearer} 头，
     *       无条件判为明文。</li>
     * </ol>
     *
     * @param text 待扫描文本
     * @return 疑似明文密钥描述；未发现时返回空列表
     */
    public static List<String> scan(String text) {
        List<String> findings = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return findings;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String prefix : SECRET_VALUE_PREFIXES) {
            if (lower.contains(prefix)) {
                findings.add("文本中出现已知凭据形态前缀: " + prefix);
            }
        }
        if (lower.contains("bearer ")) {
            findings.add("文本中出现 Bearer 凭据头");
        }
        findings.addAll(scanKeyValueAssignments(text));
        return findings;
    }

    /**
     * 扫描文本中的「键 = 值」赋值形态，按键名规则判定。
     *
     * <p><b>为什么需要这一条</b>：形如 {@code "password": "hunter2-hunter2"} 的明文
     * <b>不带任何已知前缀</b> —— 只看取值形态的规则扫不出来。
     * 而这类形态恰恰是配置文件里最常见的凭据承载方式。
     *
     * <p><b>为什么不会误报</b>：取值必须同时满足
     * 「键名命中凭据关键词」与「取值像凭据（长度 ≥ 8 且非环境变量名形态）」——
     * {@code tokenEnv: "AGENT_PLATFORM_TOKEN"} 这类引用型内容被
     * {@link #isSecretKey(String)} 排除，不会被误判。
     *
     * @param text 待扫描文本
     * @return 疑似明文密钥描述
     */
    private static List<String> scanKeyValueAssignments(String text) {
        List<String> findings = new ArrayList<>();
        java.util.regex.Matcher matcher = KEY_VALUE_PATTERN.matcher(text);
        while (matcher.find()) {
            // 三个组分别对应带双引号、带单引号、无引号的键名 —— 取第一个非空的。
            String key = firstNonBlank(matcher.group(1), matcher.group(2), matcher.group(3));
            String value = matcher.group(4);
            if (isSecretKey(key) && looksLikePlaintextSecret(value)) {
                findings.add("键名命中凭据关键词且取值疑似明文: " + key);
            }
        }
        return findings;
    }

    /**
     * 返回第一个非空白参数。
     *
     * @param values 候选值
     * @return 第一个非空白值；全为空白时返回空串
     */
    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    /**
     * 键值赋值形态 —— {@code "key": "value"} 与 {@code key=value}。
     *
     * <p><b>为什么允许引号包裹键名</b>：JSON 与 YAML 都是这个形态，
     * 而配置文件里凭据最常出现的地方正是 JSON。
     */
    private static final java.util.regex.Pattern KEY_VALUE_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?:\"([^\"]{1,64})\"|'([^']{1,64})'|([A-Za-z_][A-Za-z0-9_.-]{0,63}))"
                            + "\\s*[:=]\\s*"
                            + "[\"']?([^\"'\\s,;}\\])]{1,512})[\"']?");

    /**
     * 判断一个键是否为<b>凭据引用型</b>键（承载环境变量名或 serverId）。
     *
     * @param key 键名
     * @return 是否为引用型键
     */
    public static boolean isReferenceKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = normalize(key);
        for (String suffix : REFERENCE_KEY_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断一个键名是否命中凭据关键词。
     *
     * @param key 键名
     * @return 是否命中
     */
    public static boolean isSecretKey(String key) {
        if (key == null || key.isBlank() || isReferenceKey(key)) {
            return false;
        }
        String normalized = normalize(key);
        for (String keyword : SECRET_KEYWORDS) {
            if (normalized.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断一个取值是否<b>像</b>凭据明文。
     *
     * <p>「像」的定义：长度不小于 {@value #MIN_SECRET_LENGTH}、
     * 且不是<b>环境变量名形态</b>（全大写 + 下划线，如 {@code AGENT_PLATFORM_TOKEN}）。
     *
     * @param value 取值
     * @return 是否像凭据明文
     */
    public static boolean looksLikePlaintextSecret(String value) {
        if (value == null || value.length() < MIN_SECRET_LENGTH) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.length() < MIN_SECRET_LENGTH) {
            return false;
        }
        // 环境变量名形态（大写下划线）—— 是引用而非明文。
        boolean environmentVariableShape = trimmed.chars()
                .allMatch(character -> Character.isUpperCase(character)
                        || character == '_'
                        || Character.isDigit(character));
        if (environmentVariableShape) {
            return false;
        }
        return true;
    }

    /**
     * 归一化键名：去掉分隔符并转小写。
     *
     * <p>这样 {@code api-key} / {@code apiKey} / {@code API_KEY} 命中同一套规则。
     *
     * @param key 键名
     * @return 归一化结果
     */
    private static String normalize(String key) {
        StringBuilder builder = new StringBuilder();
        for (char character : key.toLowerCase(Locale.ROOT).toCharArray()) {
            if (character == '-' || character == '_' || character == ' ' || character == '.') {
                continue;
            }
            builder.append(character);
        }
        return builder.toString();
    }
}
