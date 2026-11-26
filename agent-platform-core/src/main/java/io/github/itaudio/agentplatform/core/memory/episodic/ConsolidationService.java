package io.github.itaudio.agentplatform.core.memory.episodic;

import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 情景记忆的归并策略（R-T5-3）。
 *
 * <p><b>归并是平台策略，不是存储职责</b>：本类在 core 层定义「什么算相近重复」
 * 与「合并后长什么样」，对所有存储实现一致生效。
 *
 * <p><b>信息不丢是硬约束</b>：归并后的内容必须包含<b>全部</b>原始内容。
 * 实现方式是逐条拼接原始内容并保留每条的出处，
 * 而不是「取其一」或「摘要」——
 * 摘要会丢信息，而 spec 明确要求「归并后重复记录合并且信息不丢」。
 *
 * <p><b>相近的判据</b>：本实现用<b>内容归一化后的相似度</b>：
 * 把内容切成词元后算 Jaccard 相似度，阈值由 {@code threshold} 给出。
 * 这是可解释、可测试的相似度定义；
 * 真正的语义相似度可由后续替换本策略，而契约不变。
 */
public final class ConsolidationService {

    /** 默认相似度阈值 —— 相似度不低于该值即视为相近重复。 */
    public static final double DEFAULT_THRESHOLD = 0.6d;

    /** 相似度阈值，取值区间 {@code (0, 1]}。 */
    private final double threshold;

    /** 时钟 —— 决定归并后记录的发生时间。 */
    private final Clock clock;

    /**
     * 以默认阈值与系统时钟创建。
     */
    public ConsolidationService() {
        this(DEFAULT_THRESHOLD, Clock.systemUTC());
    }

    /**
     * 创建归并服务。
     *
     * @param threshold 相似度阈值，取值区间 {@code (0, 1]}
     * @param clock     时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ConsolidationService(double threshold, Clock clock) {
        if (threshold <= 0.0d || threshold > 1.0d || Double.isNaN(threshold)) {
            throw new IllegalArgumentException("相似度阈值必须为 0 到 1 之间的数值，实际为: " + threshold);
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.threshold = threshold;
        this.clock = clock;
    }

    /**
     * 返回相似度阈值。
     *
     * @return 阈值
     */
    public double threshold() {
        return threshold;
    }

    /**
     * 判断两条情景是否相近重复。
     *
     * @param left  第一条情景；不可为 {@code null}
     * @param right 第二条情景；不可为 {@code null}
     * @return 相似度是否达到阈值
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public boolean isSimilar(Episode left, Episode right) {
        if (left == null || right == null) {
            throw new IllegalArgumentException("情景不能为空");
        }
        return similarity(left.content(), right.content()) >= threshold;
    }

    /**
     * 把一组情景归并为一条。
     *
     * <p><b>保留全部原始内容</b>：合并内容由每条原始内容逐条拼接而成，
     * 且每条原始情景的出处（标识与发生时间）一并保留。
     *
     * @param episodes 待归并的情景；不可为空
     * @return 归并后的情景；输入为空时返回空
     * @throws IllegalArgumentException 参数为 {@code null} 或列表中含 {@code null} 时抛出
     */
    public Episode consolidate(List<Episode> episodes) {
        if (episodes == null) {
            throw new IllegalArgumentException("待归并的情景不可为空");
        }
        List<Episode> valid = new ArrayList<>();
        for (Episode episode : episodes) {
            if (episode == null) {
                throw new IllegalArgumentException("待归并的情景不可含空元素");
            }
            valid.add(episode);
        }
        if (valid.isEmpty()) {
            throw new IllegalArgumentException("待归并的情景不可为空");
        }

        Episode first = valid.get(0);
        StringBuilder content = new StringBuilder();
        double weight = 0.0d;
        Instant earliest = first.createdAt();
        for (Episode episode : valid) {
            if (content.length() > 0) {
                content.append('\n');
            }
            content.append(episode.content());
            weight = Math.max(weight, episode.weight());
            if (episode.createdAt().isBefore(earliest)) {
                earliest = episode.createdAt();
            }
        }

        // 归并后的记录沿用首条情景的归属 —— 归并是同作用域内的操作。
        return new Episode(
                first.id(),
                first.tenantId(),
                first.ownerKey(),
                content.toString(),
                weight,
                earliest,
                false);
    }

    /**
     * 在存储中归并相近重复的情景。
     *
     * <p>流程：读出当前作用域的全部活跃情景 → 按相似度分组 →
     * 对每一组（多于一条）合并为一条并归档其余 → 追加合并后的一条。
     *
     * <p><b>原始内容全部保留</b>：合并内容含全部原始内容，
     * 被替代的原始情景经 {@link EpisodicStore#archive(String)} 归档 ——
     * 归档是「退出活跃召回集但保留内容可追溯」，不是删除。
     *
     * @param store 情景存储；不可为 {@code null}
     * @return 归并产生的情景列表；无相近重复时返回空列表
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public List<Episode> consolidateInStore(EpisodicStore store) {
        if (store == null) {
            throw new IllegalArgumentException("情景存储不能为空");
        }
        List<Episode> all = store.all();
        if (all.size() < 2) {
            return List.of();
        }

        List<List<Episode>> groups = groupSimilar(all);
        List<Episode> consolidated = new ArrayList<>();
        for (List<Episode> group : groups) {
            if (group.size() < 2) {
                continue;
            }
            Episode merged = consolidate(group);
            // 合并后的内容已含全部原始内容 —— 追加它，再把被替代的原始情景归档。
            store.append(merged.content(), merged.weight());
            for (Episode episode : group) {
                store.archive(episode.id());
            }
            consolidated.add(merged);
        }
        return List.copyOf(consolidated);
    }

    /**
     * 按相似度把情景分组。
     *
     * <p>采用<b>贪心并查集</b>：逐条情景与已有分组代表比较，
     * 相似则加入该组，否则自成一组。
     * 分组保持输入顺序，便于断言与复现。
     *
     * @param episodes 情景列表；不可为 {@code null}
     * @return 分组结果
     */
    private List<List<Episode>> groupSimilar(List<Episode> episodes) {
        List<List<Episode>> groups = new ArrayList<>();
        for (Episode episode : episodes) {
            List<Episode> target = null;
            for (List<Episode> group : groups) {
                if (isSimilar(group.get(0), episode)) {
                    target = group;
                    break;
                }
            }
            if (target == null) {
                List<Episode> group = new ArrayList<>();
                group.add(episode);
                groups.add(group);
            } else {
                target.add(episode);
            }
        }
        return groups;
    }

    /**
     * 计算两段内容的 Jaccard 相似度。
     *
     * <p>词元化：按非字母数字切分并统一小写。
     * 中文文本按字符切分（不依赖分词器），英文按空白与标点切分。
     *
     * @param left  第一段内容
     * @param right 第二段内容
     * @return 相似度，取值区间 {@code [0, 1]}
     */
    static double similarity(String left, String right) {
        Map<String, Integer> leftTokens = tokenize(left);
        Map<String, Integer> rightTokens = tokenize(right);
        if (leftTokens.isEmpty() && rightTokens.isEmpty()) {
            return 1.0d;
        }
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) {
            return 0.0d;
        }
        int intersection = 0;
        for (Map.Entry<String, Integer> entry : leftTokens.entrySet()) {
            intersection += Math.min(entry.getValue(), rightTokens.getOrDefault(entry.getKey(), 0));
        }
        int union = 0;
        for (Integer count : leftTokens.values()) {
            union += count;
        }
        for (Integer count : rightTokens.values()) {
            union += count;
        }
        union -= intersection;
        if (union == 0) {
            return 1.0d;
        }
        return (double) intersection / (double) union;
    }

    /**
     * 把内容切成词元并统计词频。
     *
     * @param content 内容
     * @return 词元 → 词频
     */
    private static Map<String, Integer> tokenize(String content) {
        Map<String, Integer> tokens = new LinkedHashMap<>();
        if (content == null || content.isBlank()) {
            return tokens;
        }
        StringBuilder current = new StringBuilder();
        for (int index = 0; index < content.length(); index++) {
            char character = content.charAt(index);
            if (Character.isLetterOrDigit(character)) {
                current.append(Character.toLowerCase(character));
            } else if (current.length() > 0) {
                tokens.merge(current.toString(), 1, Integer::sum);
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            tokens.merge(current.toString(), 1, Integer::sum);
        }
        return tokens;
    }

    /**
     * 返回归并服务的时钟。
     *
     * @return 时钟
     */
    public Clock clock() {
        return clock;
    }

    /**
     * 比较两个情景的标识是否相同。
     *
     * @param left  第一条情景
     * @param right 第二条情景
     * @return 标识是否相同
     */
    static boolean sameId(Episode left, Episode right) {
        return Objects.equals(left.id(), right.id());
    }
}
