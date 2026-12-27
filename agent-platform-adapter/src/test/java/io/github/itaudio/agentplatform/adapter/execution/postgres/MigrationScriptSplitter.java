package io.github.itaudio.agentplatform.adapter.execution.postgres;

import java.util.ArrayList;
import java.util.List;

/**
 * 把迁移脚本切成可逐条执行的语句。
 *
 * <p><b>为什么不能简单按分号切</b>：脚本里有两类分号不是语句分隔符 ——
 * <ul>
 *   <li><b>单引号字符串</b>里的分号（{@code 'PENDING'} 这种没事，但 {@code WHERE status = 'a;b'} 会炸）；</li>
 *   <li><b>美元引用块</b> {@code $$ ... $$} 里的整个 PL/pgSQL 函数体 ——
 *       它内部本来就有分号，切开后每一段都是语法错误。</li>
 * </ul>
 * 按分号硬切会让迁移在测试里失败，而生产环境手工执行却是好的 ——
 * 这种「只在测试里坏」的问题最容易被误判成测试本身有问题。
 *
 * <p><b>为什么行注释要先剥掉</b>：注释里也可能出现分号与引号，
 * 不剥掉就会被误认为字符串起点，导致后续切分全乱。
 */
public final class MigrationScriptSplitter {

    private MigrationScriptSplitter() {
    }

    /**
     * 切分脚本。
     *
     * @param script 原始脚本
     * @return 非空的语句列表（不含结尾分号）
     */
    public static List<String> split(String script) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int index = 0;
        int length = script.length();
        while (index < length) {
            char ch = script.charAt(index);

            // 行注释：跳到行尾。
            if (ch == '-' && index + 1 < length && script.charAt(index + 1) == '-') {
                while (index < length && script.charAt(index) != '\n') {
                    index++;
                }
                continue;
            }

            // 块注释：跳到结束标记。
            if (ch == '/' && index + 1 < length && script.charAt(index + 1) == '*') {
                int end = script.indexOf("*/", index + 2);
                index = end < 0 ? length : end + 2;
                continue;
            }

            // 单引号字符串：整段原样保留，内部的分号不作为分隔符。
            if (ch == '\'') {
                int start = index;
                index++;
                while (index < length) {
                    if (script.charAt(index) == '\'' && index + 1 < length
                            && script.charAt(index + 1) == '\'') {
                        index += 2;
                        continue;
                    }
                    if (script.charAt(index) == '\'') {
                        index++;
                        break;
                    }
                    index++;
                }
                current.append(script, start, index);
                continue;
            }

            // 美元引用：$tag$ ... $tag$，整段原样保留。
            if (ch == '$') {
                int tagEnd = script.indexOf('$', index + 1);
                if (tagEnd > index) {
                    String tag = script.substring(index, tagEnd + 1);
                    int close = script.indexOf(tag, tagEnd + 1);
                    if (close >= 0) {
                        current.append(script, index, close + tag.length());
                        index = close + tag.length();
                        continue;
                    }
                }
            }

            if (ch == ';') {
                addIfNotBlank(statements, current);
                current.setLength(0);
                index++;
                continue;
            }

            current.append(ch);
            index++;
        }
        addIfNotBlank(statements, current);
        return statements;
    }

    /**
     * 收集非空语句。
     *
     * @param target  目标列表
     * @param current 当前累积内容
     */
    private static void addIfNotBlank(List<String> target, StringBuilder current) {
        String statement = current.toString().trim();
        if (!statement.isEmpty()) {
            target.add(statement);
        }
    }
}
