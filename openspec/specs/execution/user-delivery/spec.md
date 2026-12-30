# execution/user-delivery Specification

## Purpose
把 Agent 面向用户的所有消息收敛到一个可审查、可去重的出口，保证消息顺序可验证且客户端在丢消息时能从服务端状态可靠重拉。

## Requirements

### Requirement: SendToUser 是唯一面向用户的输出工具

系统 SHALL 只通过 `SendToUser` 出口向用户投递文本、文件或审批控件；模型普通文本输出 MUST NOT 自动出现在用户侧。

#### Scenario: 模型产生无需打扰的中间输出

- **WHEN** Agent Loop 在运行中生成了中间推理文本但未调用 `SendToUser`
- **THEN** 用户侧不收到任何消息
- **AND** 系统不产生对外投递事件

#### Scenario: Agent 主动汇报重要进展

- **WHEN** Agent 调用 `SendToUser` 汇报进展
- **THEN** 系统经发件箱落库一条对外投递事件
- **AND** 该事件带有可审计的工具调用流水关联

### Requirement: 对外投递必须携带单调递增序号

系统 SHALL 为每个会话的对外投递事件分配单调递增 `sequence`；通知客户端时只告知数据变化与序号，不直接携带业务正文。

#### Scenario: 客户端检测到序号缺口

- **WHEN** 客户端收到的序号从 3 跳到 5
- **THEN** 客户端以数据库为准重拉序号大于 3 的消息
- **AND** 重拉结果与服务端追加消息顺序一致

### Requirement: 对外投递必须容忍至少一次重试

系统 SHALL 以「至少一次」语义投递 `SendToUser` 事件；投递重试 MUST NOT 产生重复的可见用户消息，消费方按事件标识与序号去重。

#### Scenario: 发件箱投递后进程在标记前崩溃

- **WHEN** 同一条 `SendToUser` 事件被再次投递
- **THEN** 事件标识与序号保持不变
- **AND** 消费方依据唯一标识只展示一次
