package io.github.itaudio.agentplatform.spi.capability;

import java.util.Optional;

/**
 * 任务级工作记忆存储 —— 工作记忆键值中间态的读写契约。
 *
 * <p><b>作用域</b>：每条记录归属于单个任务（{@code taskId}），
 * 任务之间互不可见；{@link #clearTask(String)} 只清理指定任务。
 *
 * <p><b>为什么在 SPI 层</b>：本契约是<b>工作记忆端口</b>的底层存储。
 * 端口由 adapter 实现（框架侧），而能力由 core 持有 —— 二者必须操作
 * <b>同一份</b>数据，否则同一个 {@code (taskId, key)} 会在两处存下互相矛盾的值，
 * 读哪条路径决定结果，记忆状态将变得不确定。
 * 把契约放在 SPI，adapter 与 core 才能共享同一个实例。
 *
 * <p><b>与长期/情景记忆的关系</b>：本接口只承载工作记忆。
 * 长期记忆与情景记忆是独立的存储契约，根本不经由本接口。
 */
public interface TaskMemoryStore {

    /**
     * 写入一条任务级记忆。
     *
     * @param taskId 任务标识；不可为空白
     * @param key    键名；不可为空白
     * @param value  值；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    void put(String taskId, String key, String value);

    /**
     * 读取一条任务级记忆。
     *
     * @param taskId 任务标识；不可为空白
     * @param key    键名；不可为空白
     * @return 值；不存在时返回空
     * @throws IllegalArgumentException 参数非法时抛出
     */
    Optional<String> get(String taskId, String key);

    /**
     * 清理某个任务的全部工作记忆。
     *
     * <p><b>只影响工作记忆</b>：长期记忆与情景记忆各自独立存储，
     * 不受本操作影响。
     *
     * @param taskId 任务标识；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    void clearTask(String taskId);
}
