# execution/execution-unit Specification

## Purpose
定义一次 Agent 执行的一致性边界与执行事实：会话聚合根、指令状态机、消息事实、工具调用流水与恢复快照。它让「执行到哪了、工具是否重复调了、失败从哪恢复、审计时谁说了什么」都能从同一套领域模型回答，而不是散落在调用链的特殊分支里。

## Requirements

### Requirement: 会话聚合根是执行的一致性边界

会话 SHALL 作为聚合根持有执行所需的一致性信息（状态与版本），MUST NOT 被当作消息容器把所有消息一次加载进内存。消息 MUST 按会话分页追加读取。

会话状态 MUST 是终态不可逆的：进入 `COMPLETED`、`FAILED`、`CANCELLED` 之后，MUST NOT 再新增指令或工具调用。

#### Scenario: 终态会话拒绝新增指令
- **WHEN** 会话状态已是 `CANCELLED`，调用方请求为其新增一条指令
- **THEN** 系统拒绝该请求并抛出领域异常，且会话状态仍为 `CANCELLED`

#### Scenario: 消息不随聚合根整体加载
- **WHEN** 某会话已累积一万条消息，读取会话聚合根
- **THEN** 返回的聚合根只含状态与版本等一致性信息，消息通过分页接口按需读取

### Requirement: 会话状态迁移必须匹配版本号

每次会话状态迁移 MUST 携带期望版本号并以条件更新的方式提交；版本不匹配时 MUST 拒绝写入，调用方 MUST 重新加载后重新判定，MUST NOT 盲目重放同一条更新。

#### Scenario: 并发迁移只有一个成功
- **WHEN** 两个线程同时基于版本 3 提交会话迁移
- **THEN** 恰好一个成功且版本变为 4，另一个收到版本冲突异常

#### Scenario: 冲突后重新判定
- **WHEN** 调用方收到版本冲突异常
- **THEN** 它重新加载会话、重新判定状态机是否仍允许该迁移，再决定是否重试

### Requirement: 指令是受校验的任务状态机

指令 MUST 按 `PLANNING → EXECUTING → VERIFYING → DONE` 迁移，异常分支为 `FAILED` 与 `CANCELLED`。非法迁移 MUST 被拒绝并抛出异常，MUST NOT 静默忽略。

每次迁移 MUST 产生一条执行事实，记录触发者与迁移原因。

#### Scenario: 非法迁移被拒绝
- **WHEN** 指令状态为 `DONE`，一次迟到的工具结果尝试把它改回 `EXECUTING`
- **THEN** 迁移被拒绝，状态仍为 `DONE`，且迟到结果作为消息事实入库

#### Scenario: 合法迁移留下事实
- **WHEN** 指令从 `PLANNING` 迁移到 `EXECUTING`
- **THEN** 系统写入一条执行事实，含触发者标识与迁移原因

### Requirement: 消息是只追加的类型化事实

消息 MUST 只追加，MUST NOT 原地改写。每条消息 MUST 携带发送方类型（用户、模型、工具、系统、对等 Agent）、消息类型（文本、工具调用请求、工具调用结果、错误、通知）与结构化载荷。

#### Scenario: 消息不可修改
- **WHEN** 任何调用方尝试更新或删除一条已写入的消息
- **THEN** 操作被拒绝（数据库层不授予该权限）

#### Scenario: 区分消息来源
- **WHEN** 查询某会话的消息流
- **THEN** 每条消息都能回答「是用户说的、模型编的，还是工具返回的」

### Requirement: 工具调用流水与工具定义分离

工具调用记录 MUST 与工具定义分离：工具定义管 Schema、权限与超时，调用记录管「这一次实际发生了什么」。

调用记录 MUST 在发起外部调用**之前**写入并生成幂等键，调用结束后补写结果。幂等键 MUST 跨重试保持稳定，MUST NOT 包含尝试次数。

#### Scenario: 先记账再调用
- **WHEN** 发起一次工具调用
- **THEN** 调用记录先以 `RUNNING` 落库，外部调用发生在落库之后

#### Scenario: 重试不改变幂等键
- **WHEN** 同一步骤同一工具第 2 次尝试
- **THEN** 幂等键与第 1 次相同，只有尝试次数递增

### Requirement: 超时不得等同于失败

调用超时 MUST 被记为 `UNKNOWN`（调用方不知道结果），MUST NOT 记为失败，MUST NOT 触发自动重放。对不支持幂等的外部接口，MUST 先查询结果或转人工确认。

#### Scenario: 超时进入未知态
- **WHEN** 调用外部邮件接口超时
- **THEN** 记录状态为 `UNKNOWN`，不自动重试

#### Scenario: 未知态可被确认
- **WHEN** 后续查询确认该次调用实际成功
- **THEN** 记录从 `UNKNOWN` 更新为 `SUCCESS`，且不产生第二次真实调用

### Requirement: 恢复快照只存恢复所需的最小数据

恢复快照 MUST 只包含计划游标、业务变量、待处理调用标识与检查点版本。它 MUST NOT 存放大段消息原文，MUST NOT 存放长期心智判断。

快照更新 MUST 以检查点版本为条件；过期快照 MUST NOT 覆盖更新的执行状态。

#### Scenario: 过期快照不覆盖新状态
- **WHEN** 用检查点版本 5 的旧快照去更新当前版本 9 的状态
- **THEN** 更新被拒绝，当前状态保持不变

#### Scenario: 快照不含长期判断
- **WHEN** 审阅恢复快照的字段
- **THEN** 其中不含任何跨会话的心智状态或用户偏好判断

### Requirement: 执行事实按租户隔离

所有执行事实表 MUST 含租户标识，仓储查询与写入 MUST 在每一处生效，MUST NOT 只在入口校验一次。幂等键的唯一约束 MUST 含租户标识。

#### Scenario: 跨租户不可见
- **WHEN** 租户 B 查询租户 A 创建的调用记录
- **THEN** 结果为空

#### Scenario: 跨租户幂等键不互相拦截
- **WHEN** 两个租户各自提交内容相同的会话与步骤标识
- **THEN** 两次调用都被接受，互不拦截

### Requirement: 执行事实的持久化在真实 PostgreSQL 上可用

迁移脚本 MUST 能在真实 PostgreSQL 上执行，契约断言 MUST 在真实 PostgreSQL 与内存实现上给出相同结论。数据库不可用时测试 MUST 逐条跳过并留下跳过计数，MUST NOT 误报为失败或从报告中消失。

#### Scenario: 迁移脚本可执行
- **WHEN** 在空的 PostgreSQL 上执行迁移脚本
- **THEN** 全部表、索引与唯一约束创建成功

#### Scenario: 内存与真实库行为一致
- **WHEN** 同一组契约断言分别跑在内存实现与 PostgreSQL 实现上
- **THEN** 两者结论一致

#### Scenario: 数据库不可用时诚实跳过
- **WHEN** Docker 环境不可用
- **THEN** 集成测试逐条标记为跳过并给出原因，构建不因此失败
