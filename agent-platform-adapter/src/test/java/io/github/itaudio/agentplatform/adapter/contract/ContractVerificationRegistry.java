package io.github.itaudio.agentplatform.adapter.contract;

import java.util.List;
import java.util.Set;

/**
 * 契约测试验证登记器 —— 把「哪个实现通过了契约测试」登记到门禁里。
 *
 * <p><b>为什么需要它</b>：
 * 契约测试的价值在于「同一端口的多个实现通过同一组断言」，
 * 但这有个前提 —— <b>所有实现都真的跑了那组断言</b>。
 * 新增实现时最容易发生的是：实现写完了、编译过了、单测也过了，
 * 但<b>没人把它加进契约测试的参数清单</b>。
 * 后果是新实现的行为与其它实现不一致，而没有任何测试会失败 ——
 * 因为每个实现的单测测的是「这个实现的行为」，不是「它与其它实现的一致性」。
 *
 * <p><b>为什么登记器在测试侧而门禁在生产侧</b>：
 * 契约断言写在测试作用域里（{@code src/test/java}），
 * 生产代码无法引用它 —— 这正是契约测试的设计意图。
 * 登记器把「已验证」这个事实写进一份共享文件，
 * 生产装配时门禁读这份文件核对。
 *
 * <p><b>为什么用文件而不是静态内存</b>：
 * 契约测试与生产装配在<b>不同的 JVM</b> 里运行
 * （前者是 surefire，后者是应用启动）。
 * 静态字段无法跨进程传递。
 */
public final class ContractVerificationRegistry {

    /** 登记文件路径。 */
    private static final java.nio.file.Path REGISTRY_FILE =
            java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "agent-platform-contract-verified.txt");

    /** 登记文件锁。 */
    private static final Object LOCK = new Object();

    private ContractVerificationRegistry() {
    }

    /**
     * 登记「某端口的某实现已通过契约测试」。
     *
     * @param portId           端口标识
     * @param implementationId 实现标识
     */
    public static void markVerified(String portId, String implementationId) {
        synchronized (LOCK) {
            try {
                java.nio.file.Files.createDirectories(REGISTRY_FILE.getParent());
                java.nio.file.Files.writeString(
                        REGISTRY_FILE,
                        portId + "=" + implementationId + System.lineSeparator(),
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证登记失败: " + REGISTRY_FILE, e);
            }
        }
    }

    /**
     * 读取已登记的验证记录。
     *
     * @return 「端口标识=实现标识」的行清单；无记录时返回空列表
     */
    public static List<String> readLines() {
        synchronized (LOCK) {
            if (!java.nio.file.Files.exists(REGISTRY_FILE)) {
                return List.of();
            }
            try {
                return java.nio.file.Files.readAllLines(REGISTRY_FILE).stream()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty())
                        .toList();
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证记录读取失败: " + REGISTRY_FILE, e);
            }
        }
    }

    /**
     * 把登记文件读进门禁。
     *
     * <p><b>为什么用 {@code Consumer} 而不是直接依赖门禁类</b>：
     * 门禁类在 {@code core} 模块，而 adapter 依赖 core 会造成
     * 「adapter 依赖 core、core 又依赖 adapter」的循环 ——
     * 依赖方向是「core → adapter」，不能反。
     * 因此这里只暴露与门禁无关的原始记录，由调用方（core 侧或装配层）自行装配进门禁。
     *
     * @param consumer 消费「端口标识」与「实现标识」的回调
     * @return 已登记的实现标识集合
     */
    public static Set<String> forEachVerified(
            java.util.function.BiConsumer<String, String> consumer) {
        Set<String> ids = new java.util.LinkedHashSet<>();
        for (String line : readLines()) {
            int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String portId = line.substring(0, separator).trim();
            String implementationId = line.substring(separator + 1).trim();
            consumer.accept(portId, implementationId);
            ids.add(implementationId);
        }
        return ids;
    }

    /**
     * 清空登记文件 —— 供测试隔离使用。
     */
    public static void clear() {
        synchronized (LOCK) {
            try {
                java.nio.file.Files.deleteIfExists(REGISTRY_FILE);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证记录清空失败: " + REGISTRY_FILE, e);
            }
        }
    }
}
