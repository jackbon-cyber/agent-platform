package io.github.itaudio.agentplatform.spi.loop;

import java.time.Instant;

/**
 * 状态记录 —— 任务项的一次状态变化。
 *
 * <p><b>不可变</b>：状态变化以<b>追加</b>的方式发生，
 * 而不是修改既有记录。因此本类是值对象，不提供任何 setter。
 *
 * <p><b>为什么追加而不是更新</b>：
 * 文章说「每次状态变化都必须追加证据，不能覆盖首次失败记录」。
 * 若用 UPDATE 语义，「不能覆盖」只能靠约定或数据库触发器保证；
 * 用追加式，<b>覆盖在数据模型层面就不可能发生</b>。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class LoopStateRecord {

    /**
     * 记录标识 —— 由持久化层生成。
     */
    private final String recordId;

    /**
     * 任务项标识。
     */
    private final String taskId;

    /**
     * 本次流转到的状态。
     */
    private final LoopState state;

    /**
     * 发起本次流转的角色。
     */
    private final LoopRole role;

    /**
     * 本次流转携带的证据包。
     */
    private final EvidenceBundle evidence;

    /**
     * 本次流转时的版本绑定。
     */
    private final VersionBinding versionBinding;

    /**
     * 流转发生的时间。
     */
    private final Instant occurredAt;

    /**
     * 构造状态记录。
     *
     * @param recordId       记录标识；不可为空白
     * @param taskId         任务项标识；不可为空白
     * @param state          本次流转到的状态；不可为 {@code null}
     * @param role           发起流转的角色；不可为 {@code null}
     * @param evidence       证据包；不可为 {@code null}
     * @param versionBinding 版本绑定；不可为 {@code null}
     * @param occurredAt     流转时间；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopStateRecord(String recordId, String taskId, LoopState state, LoopRole role,
                           EvidenceBundle evidence, VersionBinding versionBinding,
                           Instant occurredAt) {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (state == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
        if (role == null) {
            throw new IllegalArgumentException("角色不能为空");
        }
        if (evidence == null) {
            throw new IllegalArgumentException("证据包不能为空");
        }
        if (versionBinding == null) {
            throw new IllegalArgumentException("版本绑定不能为空");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("流转时间不能为空");
        }
        this.recordId = recordId.trim();
        this.taskId = taskId.trim();
        this.state = state;
        this.role = role;
        this.evidence = evidence;
        this.versionBinding = versionBinding;
        this.occurredAt = occurredAt;
    }

    /**
     * 返回记录标识。
     *
     * @return 记录标识；不可为 {@code null}
     */
    public String recordId() {
        return recordId;
    }

    /**
     * 返回任务项标识。
     *
     * @return 任务项标识；不可为 {@code null}
     */
    public String taskId() {
        return taskId;
    }

    /**
     * 返回本次流转到的状态。
     *
     * @return 状态；不可为 {@code null}
     */
    public LoopState state() {
        return state;
    }

    /**
     * 返回发起本次流转的角色。
     *
     * @return 角色；不可为 {@code null}
     */
    public LoopRole role() {
        return role;
    }

    /**
     * 返回本次流转携带的证据包。
     *
     * @return 证据包；不可为 {@code null}
     */
    public EvidenceBundle evidence() {
        return evidence;
    }

    /**
     * 返回本次流转时的版本绑定。
     *
     * @return 版本绑定；不可为 {@code null}
     */
    public VersionBinding versionBinding() {
        return versionBinding;
    }

    /**
     * 返回流转发生的时间。
     *
     * @return 流转时间；不可为 {@code null}
     */
    public Instant occurredAt() {
        return occurredAt;
    }
}
