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
 *
 * <p><b>为什么登记文件要按工作区隔离</b>：
 * 登记文件若使用<b>全局固定名</b>，那么同一台机器上并行开发的不同分支
 * （例如 git worktree）会把登记写进<b>同一份文件</b> ——
 * 一个分支引入的实现会被另一个分支的核对读到，
 * 表现为「清单与实际登记不一致」这类<b>与被测行为无关</b>的失败。
 * 更糟的是：分支 A 已登记的实现会<b>冒充</b>分支 B 的验证凭据，
 * 让门禁放行分支 B 里从未跑过的实现 ——
 * 那正是这份登记文件要防止的事。
 * 因此文件名带上<b>工作区路径的哈希</b>，
 * 让不同 worktree、不同项目副本各自独立。
 */
public final class ContractVerificationRegistry {

    /** 登记文件所在目录。 */
    private static final java.nio.file.Path REGISTRY_DIRECTORY =
            java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "agent-platform-contract-verified");

    /** 登记文件锁。 */
    private static final Object LOCK = new Object();

    private ContractVerificationRegistry() {
    }

    /**
     * 登记文件路径 —— 按工作区隔离。
     *
     * <p><b>为什么用「工作区标识」而不是全局固定名</b>：
     * 全局固定名会让同一台机器上并行开发的多个 git worktree
     * 把登记写进<b>同一份文件</b> ——
     * 一个分支的实现会被另一个分支的核对读到，
     * 表现为「清单与实际登记不一致」这类<b>与被测行为无关</b>的失败。
     * 更糟的是别的分支已登记的实现会<b>冒充</b>本分支的验证凭据，
     * 让门禁放行本分支里从未跑过的实现 ——
     * 那正是这份登记文件要防止的事。
     *
     * <p><b>为什么隔离键取工作区标识而不是工作目录</b>：
     * 写入方在 adapter 模块、读取方在 core 模块，
     * 而 surefire 的默认工作目录是<b>各模块的 basedir</b> ——
     * 用工作目录会让两者落到不同文件，门禁永远读到空登记，
     * 守卫被静默削弱。工作区标识由父 pom 统一注入，对所有模块是同一个值。
     *
     * @return 登记文件路径
     */
    public static java.nio.file.Path registryFile() {
        String workspace = System.getProperty("agent.platform.workspace.id");
        if (workspace == null || workspace.isBlank()) {
            // 【为什么要有兜底】
            // 非 surefire 环境（例如 IDE 直接运行单个测试类）拿不到父 pom 注入的属性。
            // 此时退回工作目录 —— 隔离强度下降，但不会因缺属性而崩掉。
            workspace = System.getProperty("user.dir", "default");
        }
        // 【为什么用 SHA-256 而不是 hashCode】
        // hashCode 只有 32 位，理论上会碰撞；
        // 两个工作区撞到同一个文件名会让彼此的凭据互相污染 ——
        // 那正是本隔离要防止的失效模式，不能用一个可能碰撞的键去防它。
        String digest = sha256Hex(workspace);
        return REGISTRY_DIRECTORY.resolve(digest + ".txt");
    }

    /**
     * 计算字符串的 SHA-256 十六进制摘要。
     *
     * @param value 待摘要的字符串
     * @return 十六进制摘要
     */
    private static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 摘要算法不可用", e);
        }
    }

    /**
     * 登记「某端口的某实现已通过契约测试」。
     *
     * @param portId           端口标识
     * @param implementationId 实现标识
     */
    public static void markVerified(String portId, String implementationId) {
        synchronized (LOCK) {
            java.nio.file.Path file = registryFile();
            try {
                java.nio.file.Files.createDirectories(file.getParent());
                java.nio.file.Files.writeString(
                        file,
                        portId + "=" + implementationId + System.lineSeparator(),
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证登记失败: " + file, e);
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
            java.nio.file.Path file = registryFile();
            if (!java.nio.file.Files.exists(file)) {
                return List.of();
            }
            try {
                return java.nio.file.Files.readAllLines(file).stream()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty())
                        .toList();
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证记录读取失败: " + file, e);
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
                java.nio.file.Files.deleteIfExists(registryFile());
            } catch (java.io.IOException e) {
                throw new IllegalStateException("契约验证记录清空失败: " + registryFile(), e);
            }
        }
    }
}
