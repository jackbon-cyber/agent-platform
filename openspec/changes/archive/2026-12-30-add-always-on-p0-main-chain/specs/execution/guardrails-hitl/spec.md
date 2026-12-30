# Spec Delta

## MODIFIED Requirements

### Requirement: 高危动作必须先获得人工批准

系统 SHALL 在执行被判定为高危的工具调用前要求一条有效的批准记录。

未经批准或批准已失效时 MUST NOT 放行该调用。高危动作的有效批准窗口为 15 秒；超时未决时审批单进入 `EXPIRED` 终态，系统按 Fail-Closed 默认拒绝并不执行工具。

#### Scenario: 未批准不放行

- **WHEN** 一个高危调用没有批准记录
- **THEN** 它不被放行
- **AND** 其状态为待审批

#### Scenario: 已批准才放行

- **WHEN** 高危调用有未过期且已批准的记录
- **THEN** 允许放行

#### Scenario: 过期批准不放行

- **WHEN** 批准记录已过期
- **THEN** 不再放行
- **AND** 必须重新申请

#### Scenario: 15 秒内无人响应默认拒绝

- **WHEN** 一条高危审批单在 15 秒内既未批准也未拒绝
- **THEN** 该审批单被判定为 `EXPIRED`
- **AND** 对应工具调用被阻塞，不得产生外部副作用
