package io.github.itaudio.agentplatform.spi.memory;

/**
 * 记忆的作用域 —— 决定「谁的记忆」。
 *
 * <p><b>两个维度</b>：
 * <ul>
 *   <li>{@code tenantId} —— 租户维度：多租户隔离，跨租户的记忆互不可见；</li>
 *   <li>{@code ownerKey} —— 归属主体维度：同一租户内的具体用户 / 智能体 / 主体。</li>
 * </ul>
 *
 * <p><b>为什么是两个维度而不是一个</b>：多租户系统里「同一租户下的不同用户」
 * 与「不同租户下的同一用户」是两回事 —— 只用一个键会同时丢掉租户隔离或主体隔离。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型，不含任何数据库 / 向量库 /
 * 记忆框架的类型。
 *
 * @param tenantId 租户标识；不可为空白
 * @param ownerKey 归属主体标识；不可为空白
 */
public record MemoryScope(String tenantId, String ownerKey) {

    /**
     * 规范化构造：拒绝空白标识。
     *
     * <p>空白的作用域意味着「无归属」—— 那会让作用域过滤退化为不设防，
     * 因此在构造期就拒绝，而不是等到存储层才发现。
     *
     * @throws IllegalArgumentException 任一标识为 {@code null} 或空白时抛出
     */
    public MemoryScope {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (ownerKey == null || ownerKey.isBlank()) {
            throw new IllegalArgumentException("归属主体标识不能为空");
        }
        tenantId = tenantId.trim();
        ownerKey = ownerKey.trim();
    }
}
