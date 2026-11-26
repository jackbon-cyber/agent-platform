package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * 工作区声明 —— 智能体运行时的文件工作区模式与路径。
 *
 * <p><b>为什么平台定义里需要这一段</b>：既有「Markdown + YAML 前置元数据」格式
 * 用 {@code workspace.mode} / {@code workspace.path} 表达智能体的工作区语义，
 * 而互操作要求转换 SHALL <b>保留工作区模式</b>。
 * 若平台定义无处安放，转换就只能丢弃它 —— 那是语义不等价。
 *
 * <p><b>不引入新的能力标识</b>：工作区不是一项「能力」，
 * 它是智能体定义的一段结构性声明；把它登记为能力会破坏
 * 「能力标识全表固定 14 项」的契约（R-T5-4）。
 *
 * @param mode 工作区模式（如 {@code shared} / {@code isolated}）；为空表示不限制
 * @param path 工作区路径；为空表示由运行时决定
 */
public record WorkspaceSpec(
        String mode,
        String path) {

    /**
     * 规范化构造：两个字段缺省时保留 {@code null}（表示「未声明」）。
     */
    @JsonCreator
    public WorkspaceSpec {
    }

    /**
     * 规范化：字段为 {@code null} 时保留 {@code null}。
     *
     * @return 字段齐备的工作区声明
     */
    public WorkspaceSpec normalized() {
        return new WorkspaceSpec(mode, path);
    }
}
