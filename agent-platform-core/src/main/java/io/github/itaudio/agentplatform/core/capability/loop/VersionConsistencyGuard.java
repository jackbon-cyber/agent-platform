package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;

/**
 * 守卫三 —— 版本一致性。
 *
 * <p><b>为什么必须在复验前拦截版本不一致</b>：
 * 闭环里最高频的翻车方式是「开发改的是分支 A、部署的是分支 B、
 * 测试重跑了一遍 B」。三者一旦不对应，复验跑得再绿也说明不了问题被修好了。
 *
 * <p><b>为什么是拒绝而不是警告</b>：
 * 警告可以被忽略，拒绝不能。版本不一致时放行复验，
 * 等于允许用「B 的绿」去证明「A 的问题被修好了」。
 *
 * <p><b>适用范围</b>：只在复验路径（{@link LoopState#RESOLVE} 与
 * {@link LoopState#REOPEN}）校验。其余状态的版本字段由证据准入清单管。
 */
public final class VersionConsistencyGuard {

    /**
     * 校验复验路径上的版本一致性。
     *
     * @param record 待追加的状态记录；不可为 {@code null}
     * @throws IllegalStateException 版本不一致或缺少必要版本字段时抛出
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public void checkForVerify(LoopStateRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("状态记录不能为空");
        }
        VersionBinding binding = record.versionBinding();
        String targetBuild = binding.targetBuild();
        String deployedBuild = binding.deployedBuild();
        if (targetBuild == null) {
            throw new IllegalStateException(
                    "任务项 " + record.taskId() + " 缺少目标构建标识，无法复验 —— "
                            + "修复交付必须声明要部署的构建");
        }
        if (deployedBuild == null) {
            throw new IllegalStateException(
                    "任务项 " + record.taskId() + " 缺少部署构建标识，无法复验 —— "
                            + "必须先记录测试环境上实际运行的构建");
        }
        if (!targetBuild.equals(deployedBuild)) {
            throw new IllegalStateException(
                    "任务项 " + record.taskId() + " 的版本不一致：目标构建为 " + targetBuild
                            + "，实际部署构建为 " + deployedBuild + "；版本不一致时拒绝复验");
        }
    }
}
