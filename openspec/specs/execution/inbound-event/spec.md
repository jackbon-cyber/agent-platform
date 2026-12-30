# execution/inbound-event Specification

## Purpose
将手机、Web、Slack、邮件、定时任务、Webhook 与其他 Agent 的触发输入归一化为统一事件，保证重复投递不产生重复任务，并把不可信来源标注到事件事实中。

## Requirements

### Requirement: 渠道事件必须按外部事件标识原子去重

系统 SHALL 以 `tenantId + channelType + externalEventId` 作为渠道事件的唯一身份；相同身份的重复投递 MUST NOT 创建第二条事件或第二条执行指令，并返回既有事件结果。

#### Scenario: 同一事件被网络重试重复投递

- **WHEN** 同一租户、同一渠道、同一 `externalEventId` 的事件被提交两次
- **THEN** 系统只登记一条事件事实
- **AND** 两次返回同一个事件标识与同一个去重结果

#### Scenario: 不同租户使用相同外部事件标识

- **WHEN** 两个租户分别提交相同 `externalEventId` 的事件
- **THEN** 系统各登记一条事件事实
- **AND** 二者的执行指令互不关联

### Requirement: 事件必须携带会话归属与来源可信度

系统 SHALL 记录每个事件的会话标识、渠道类型与来源可信度；来自邮件、Webhook 与外部渠道的内容 MUST 标记为不可信，不得等同于用户直接指令。

#### Scenario: 不可信外部事件进入系统

- **WHEN** 一封邮件或 Webhook 事件被接入
- **THEN** 事件记录中来源可信度为不可信
- **AND** 事件可被路由到既有会话但不被标记为用户本人指令

#### Scenario: 同一会话跨渠道继续对话

- **WHEN** 用户先经 Web 提交目标，随后经手机补充要求且携带相同会话标识
- **THEN** 两条事件归属同一会话
- **AND** 后续执行读取同一份服务端状态

### Requirement: 事件去重必须跨存储实现一致

事件去重 SHALL 由存储层的唯一约束原子保证，而非先查后插；内存实现与 PostgreSQL 实现 MUST 通过同一组契约断言。

#### Scenario: 并发重复提交

- **WHEN** 两个并发请求同时提交同一事件身份
- **THEN** 仅一个请求创建事件
- **AND** 另一个请求获取既有事件而不报错
