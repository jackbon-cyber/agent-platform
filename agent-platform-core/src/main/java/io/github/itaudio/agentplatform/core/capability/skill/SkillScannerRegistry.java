package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.spi.skill.SkillScanner;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 技能安全扫描器注册表 —— 平台侧的<b>扫描器选择</b>逻辑。
 *
 * <p><b>为什么需要它</b>：
 * {@code security.threat} 端口的实现（HTTP 扫描服务、本地规则扫描）
 * 在端口层被解析出来，
 * 而能力侧（{@code SkillCapability}）需要一个 {@link SkillScanner} ——
 * 两者契约不同（端口面向任意文本扫描，能力侧面向技能准入），
 * 中间需要一次<b>契约桥接</b>。
 * 本注册表是那个「桥接后的实例」的落点。
 *
 * <p><b>与另两个注册表同构</b>：
 * 后端选择与扫描器选择都是「装配期按配置解析一个已注册的契约实现」，
 * 错误语义也一致 ——
 * <b>不可用即装配期失败，不静默回退</b>。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link SkillScanner} 契约。
 */
public final class SkillScannerRegistry {

    /** 扫描器标识 → 扫描器实现。 */
    private final Map<String, SkillScanner> scanners = new LinkedHashMap<>();

    /**
     * 部署级默认扫描器 —— 由端口绑定阶段写入。
     *
     * <p><b>为什么需要它</b>：
     * 端口桥接后的扫描器标识带实现标识后缀
     * （{@code port:security.threat.http}），
     * 每次部署选中的实现可能不同 ——
     * 能力装配期需要「取当前部署生效的那个」，
     * 而不是一个写死的标识。
     *
     * <p><b>为空表示未接入端口绑定</b>：
     * 此时能力仍用构造注入的扫描器或平台内置保守扫描器 ——
     * 既有行为完全不变。
     */
    private volatile SkillScanner deploymentDefault;

    /**
     * 登记<b>部署级默认扫描器</b> —— 端口绑定阶段写入。
     *
     * @param scanner 部署级默认扫描器；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 扫描器为 {@code null} 时抛出
     */
    public SkillScannerRegistry registerDeploymentDefault(SkillScanner scanner) {
        if (scanner == null) {
            throw new IllegalArgumentException("部署级默认技能安全扫描器不能为空");
        }
        this.deploymentDefault = scanner;
        return this;
    }

    /**
     * 返回部署级默认扫描器。
     *
     * @return 部署级默认扫描器；未接入端口绑定时返回空
     */
    public Optional<SkillScanner> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 注册一个技能安全扫描器。
     *
     * @param scannerId 扫描器标识；不可为空白
     * @param scanner   扫描器实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public SkillScannerRegistry register(String scannerId, SkillScanner scanner) {
        if (scannerId == null || scannerId.isBlank()) {
            throw new IllegalArgumentException("技能安全扫描器标识不能为空");
        }
        if (scanner == null) {
            throw new IllegalArgumentException("技能安全扫描器不能为空");
        }
        scanners.put(scannerId, scanner);
        return this;
    }

    /**
     * 解析指定标识的技能安全扫描器。
     *
     * @param scannerId 扫描器标识；不可为空白
     * @return 扫描器实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 扫描器未注册时抛出
     */
    public SkillScanner resolve(String scannerId) {
        if (scannerId == null || scannerId.isBlank()) {
            throw new IllegalArgumentException("技能安全扫描器标识不能为空");
        }
        SkillScanner scanner = scanners.get(scannerId);
        if (scanner == null) {
            throw new IllegalStateException(
                    "配置的技能安全扫描器在当前环境不可用: " + scannerId
                            + "，已注册的可用扫描器: " + scanners.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return scanner;
    }

    /**
     * 查找指定标识的技能安全扫描器，不抛异常。
     *
     * @param scannerId 扫描器标识；不可为空白
     * @return 扫描器实现；未注册时返回空
     */
    public Optional<SkillScanner> find(String scannerId) {
        if (scannerId == null || scannerId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(scanners.get(scannerId));
    }

    /**
     * 返回全部已注册的扫描器标识。
     *
     * @return 扫描器标识集合
     */
    public Set<String> registeredScannerIds() {
        return Set.copyOf(scanners.keySet());
    }
}
