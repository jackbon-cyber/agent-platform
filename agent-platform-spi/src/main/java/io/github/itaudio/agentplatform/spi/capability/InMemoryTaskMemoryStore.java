package io.github.itaudio.agentplatform.spi.capability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存态的任务级工作记忆存储。
 *
 * <p><b>隔离保证</b>：每个任务一条独立的键值映射，
 * {@link #clearTask(String)} 只移除该任务自身的映射，
 * 其余任务的数据不受影响。长期记忆与情景记忆是<b>另外的存储契约</b>
 * （Task 5 实现），与本类<b>没有任何共享状态</b> ——
 * 因此「清理工作记忆不影响长期/情景记忆」是结构性保证，而非约定。
 *
 * <p><b>并发</b>：任务 → 映射的表用并发映射，任务内的键值映射用同步块保护。
 *
 * <p><b>为什么在 SPI 层</b>：工作记忆端口（adapter 实现）与工作记忆能力
 * （core 持有）必须操作<b>同一份</b>数据 ——
 * 见 {@link TaskMemoryStore} 的说明。
 */
public final class InMemoryTaskMemoryStore implements TaskMemoryStore {

    /** 任务标识 → 该任务的键值映射。 */
    private final Map<String, Map<String, String>> tasks = new ConcurrentHashMap<>();

    @Override
    public void put(String taskId, String key, String value) {
        String normalizedTaskId = requireTaskId(taskId);
        String normalizedKey = requireKey(key);
        if (value == null) {
            throw new IllegalArgumentException("值不能为空");
        }
        tasks.computeIfAbsent(normalizedTaskId, id -> new LinkedHashMap<>())
                .put(normalizedKey, value);
    }

    @Override
    public Optional<String> get(String taskId, String key) {
        String normalizedTaskId = requireTaskId(taskId);
        String normalizedKey = requireKey(key);
        Map<String, String> entries = tasks.get(normalizedTaskId);
        if (entries == null) {
            return Optional.empty();
        }
        synchronized (entries) {
            return Optional.ofNullable(entries.get(normalizedKey));
        }
    }

    @Override
    public void clearTask(String taskId) {
        String normalizedTaskId = requireTaskId(taskId);
        tasks.remove(normalizedTaskId);
    }

    /**
     * 校验并规范化任务标识。
     *
     * @param taskId 任务标识
     * @return 去除首尾空白后的任务标识
     * @throws IllegalArgumentException 标识为 {@code null} 或空白时抛出
     */
    private static String requireTaskId(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务标识不能为空");
        }
        return taskId.trim();
    }

    /**
     * 校验并规范化键名。
     *
     * @param key 键名
     * @return 去除首尾空白后的键名
     * @throws IllegalArgumentException 键名为 {@code null} 或空白时抛出
     */
    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("键名不能为空");
        }
        return key.trim();
    }
}
