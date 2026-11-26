package io.github.itaudio.agentplatform.bi.query;

import java.util.List;
import java.util.Locale;

/**
 * 只读护栏 —— 检查 SQL 是否只含只读操作。
 *
 * <p><b>这是护栏，不是解析器</b>：
 * 真正的只读保障在<b>数据库账号权限</b> ——
 * 取数用的账号根本没有 INSERT / UPDATE / DELETE 权限，
 * 那是数据库层面的硬约束，绕不过去。
 * 本类是<b>第二道</b>防线：它能在 SQL 到达数据库之前就拒绝，
 * 给出比「数据库权限不足」更可诊断的错误。
 *
 * <p><b>为什么用关键字匹配而不是完整解析</b>：
 * 完整解析需要一个 SQL 解析器依赖，而护栏的价值恰恰在于
 * 「出问题时它还能用」。护栏越简单、依赖越少，
 * 它在故障时还在的概率就越高。
 *
 * <p><b>为什么不能误伤</b>：
 * 关键字匹配最大的风险是把只读语句当成写操作 ——
 * 例如 {@code SELECT updated_at FROM t} 里的 {@code updated_at}
 * 含有 {@code update}。
 * 因此匹配按<b>单词边界</b>而非子串进行。
 *
 * <p><b>为什么跳过字符串字面量</b>：
 * 过滤值来自用户输入，它可能合法地含有 {@code "DROP"} 这类词 ——
 * 比如「按退单原因 DROP 筛选」。
 * 若连字面量一起扫，这类查询会被误拒 ——
 * 而误拒一个只读查询，用户看到的是「系统坏了」而不是「这个值不安全」。
 * 字符串字面量里的内容<b>不是 SQL 语句</b>，扫它没有意义。
 */
public final class ReadOnlyGuard {

    /** 禁止出现的写操作关键字。 */
    public static final List<String> FORBIDDEN_KEYWORDS = List.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "TRUNCATE", "CREATE", "GRANT", "REVOKE");

    /**
     * 校验 SQL 为只读。
     *
     * @param sql SQL 文本；不可为空白
     * @throws IllegalArgumentException SQL 为空白时抛出
     * @throws ReadOnlyViolationException 含写操作时抛出
     */
    public void assertReadOnly(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 文本不能为空");
        }
        String codePart = stripStringLiterals(sql).toUpperCase(Locale.ROOT);
        for (String keyword : FORBIDDEN_KEYWORDS) {
            if (containsWord(codePart, keyword)) {
                throw new ReadOnlyViolationException(keyword, sql);
            }
        }
    }

    /**
     * 去掉 SQL 中的字符串字面量，只保留代码部分。
     *
     * <p>字面量以单引号界定，成对出现；
     * 字面量内的单引号按 SQL 标准写成两个（{@code ''}），
     * 因此遇到成对的 {@code ''} 时视为字面量内容而非结束符。
     *
     * @param sql SQL 文本
     * @return 去掉字面量后的代码部分
     */
    private String stripStringLiterals(String sql) {
        StringBuilder stripped = new StringBuilder(sql.length());
        boolean inLiteral = false;
        int index = 0;
        while (index < sql.length()) {
            char character = sql.charAt(index);
            if (character == '\'') {
                if (inLiteral && index + 1 < sql.length() && sql.charAt(index + 1) == '\'') {
                    // 字面量内的转义引号 —— 整个跳过。
                    index += 2;
                    continue;
                }
                inLiteral = !inLiteral;
                index++;
                // 用空格占位，保持后续关键字的单词边界不被粘连。
                stripped.append(' ');
                continue;
            }
            if (!inLiteral) {
                stripped.append(character);
            }
            index++;
        }
        return stripped.toString();
    }

    /**
     * 判断文本中是否出现完整的<b>单词</b> {@code keyword}。
     *
     * <p>单词边界的判定：关键字前后不能紧邻「字母、数字或下划线」。
     * 这样 {@code updated_at} 不会被判为含 {@code UPDATE}，
     * 而 {@code DELETE FROM} 会被判为含 {@code DELETE}。
     *
     * @param text    已转成大写的文本
     * @param keyword 关键字（大写）
     * @return 含该单词时为 {@code true}
     */
    private boolean containsWord(String text, String keyword) {
        int fromIndex = 0;
        while (true) {
            int found = text.indexOf(keyword, fromIndex);
            if (found < 0) {
                return false;
            }
            boolean boundaryBefore = found == 0 || !isWordCharacter(text.charAt(found - 1));
            int endIndex = found + keyword.length();
            boolean boundaryAfter =
                    endIndex >= text.length() || !isWordCharacter(text.charAt(endIndex));
            if (boundaryBefore && boundaryAfter) {
                return true;
            }
            fromIndex = found + 1;
        }
    }

    /**
     * 判断字符是否构成单词的一部分。
     *
     * @param character 字符
     * @return 是字母、数字或下划线时为 {@code true}
     */
    private boolean isWordCharacter(char character) {
        return Character.isLetterOrDigit(character) || character == '_';
    }

    /**
     * 只读违规异常。
     *
     * <p><b>异常必须携带违规关键字</b>：
     * 诊断时需要立刻知道是哪个词触发的 ——
     * 「SQL 含有写操作」是没法定位的，「SQL 含有写操作 DROP」才能。
     */
    public static class ReadOnlyViolationException extends RuntimeException {

        /** 触发的关键字。 */
        private final String keyword;

        /**
         * 以关键字与 SQL 构造。
         *
         * @param keyword 触发的关键字
         * @param sql     被拒绝的 SQL
         */
        public ReadOnlyViolationException(String keyword, String sql) {
            super("SQL 含有写操作关键字 " + keyword + "，只读查询不允许: " + sql);
            this.keyword = keyword;
        }

        /**
         * 取触发的关键字。
         *
         * @return 关键字
         */
        public String keyword() {
            return keyword;
        }
    }
}
