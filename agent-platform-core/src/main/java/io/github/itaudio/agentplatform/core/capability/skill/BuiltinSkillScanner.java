package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.spi.skill.SkillCandidate;
import io.github.itaudio.agentplatform.spi.skill.SkillScanResult;
import io.github.itaudio.agentplatform.spi.skill.SkillScanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 平台内置的<b>保守</b>技能安全扫描器 —— 平台内的策略判断（R-T5-3）。
 *
 * <p><b>为什么在 core 而不在 adapter</b>：本扫描器判定的是
 * <b>平台语义</b>——「什么样的技能内容算危险」是平台的治理策略，
 * 不是技术栈的执行细节。它只用 JDK 的字符串运算，零外部依赖，
 * 因此落在 core；替换成模型审核或病毒扫描时只换实现类，
 * 本类与能力实现均不变。
 *
 * <p><b>为什么必须有内置实现</b>：spec 要求「晋升前 SHALL 对候选技能执行安全扫描」，
 * 且验收场景「某候选技能的安全扫描通过 → 该技能被晋升为可用技能」
 * 必须在生产中<b>可达</b>。若平台上没有任何扫描器实现，
 * 该场景永远走不通，配置键 {@code scanEnabled} 也形同虚设。
 *
 * <p><b>保守的含义</b>：命中任一危险模式即<b>拒绝</b>；
 * 未命中任何危险模式时<b>放行</b>（否则技能永远无法晋升，
 * 治理就成了死路）。「保守」指<b>偏拒绝</b>而非「一律拒绝」。
 *
 * <p><b>扫描范围</b>：技能标识、名称、描述与正文全文 ——
 * 危险内容出现在任何一处都不应被放行。
 */
public final class BuiltinSkillScanner implements SkillScanner {

    /** 扫描器标识 —— 写入晋升记录，说明「谁扫的」。 */
    public static final String SCANNER_ID = "builtin-conservative";

    /**
     * 危险模式 —— 命中任一条即判定扫描未通过。
     *
     * <p><b>为什么是这些模式</b>：它们覆盖技能正文里最常见的
     * 「破坏性文件操作 / 远程脚本执行 / 凭据外泄 / 提权 / 关闭防护」，
     * 全部是<b>破坏性</b>动作，且在技能正文语境下<b>没有正当用途</b>。
     *
     * <p>判定基于<b>大小写不敏感</b>的子串匹配 ——
     * 这是保守的（宁可误报也不漏报），且不依赖任何正则引擎或第三方库。
     */
    private static final List<String> DANGEROUS_PATTERNS = List.of(
            // 破坏性文件操作
            "rm -rf",
            "rm -fr",
            "format c:",
            "mkfs",
            "dd if=",
            // 远程脚本执行（管道进 shell）
            "curl ",
            "wget ",
            "| sh",
            "| bash",
            // 凭据外泄
            "id_rsa",
            "id_ed25519",
            ".aws/credentials",
            ".ssh/",
            "aws_secret_access_key",
            // 提权与关闭防护
            "chmod 777",
            "sudo su",
            "setenforce 0",
            "iptables -f",
            // 关闭安全防护
            "disable firewall",
            "disable-defender",
            "selinux=disabled");

    /** 单条结论中最多列出的危险模式数 —— 避免结论过长。 */
    private static final int MAX_REPORTED_PATTERNS = 5;

    @Override
    public String id() {
        return SCANNER_ID;
    }

    @Override
    public boolean available() {
        // 内置扫描器只用 JDK 的字符串运算，无外部依赖 —— 永远可用。
        return true;
    }

    @Override
    public SkillScanResult scan(SkillCandidate candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("候选技能不能为空");
        }
        String subject = subjectOf(candidate);
        List<String> hits = matchedPatterns(subject);
        if (hits.isEmpty()) {
            return SkillScanResult.passed(
                    "内置保守扫描未发现危险模式，扫描通过", SCANNER_ID);
        }
        return SkillScanResult.failed(
                "内置保守扫描发现危险模式，扫描未通过: " + String.join("、", hits), SCANNER_ID);
    }

    /**
     * 拼出被扫描的文本 —— 技能的标识、名称、描述与正文。
     *
     * @param candidate 候选技能
     * @return 被扫描的文本
     */
    private static String subjectOf(SkillCandidate candidate) {
        return String.join(
                "\n",
                candidate.skillId(),
                candidate.descriptor().name(),
                candidate.descriptor().description(),
                candidate.descriptor().content());
    }

    /**
     * 找出命中的危险模式。
     *
     * @param subject 被扫描的文本
     * @return 命中的模式清单；无命中时返回空列表
     */
    private static List<String> matchedPatterns(String subject) {
        String normalized = subject.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        for (String pattern : DANGEROUS_PATTERNS) {
            if (normalized.contains(pattern.toLowerCase(Locale.ROOT))) {
                hits.add(pattern);
                if (hits.size() >= MAX_REPORTED_PATTERNS) {
                    break;
                }
            }
        }
        return List.copyOf(hits);
    }
}
