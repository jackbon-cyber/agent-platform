# 第 5 层　子 Agent 业务逻辑层

> 端口：`orchestration.subagent`（`SubAgentExecutorPort`）　实现：进程内（生产）/ 降级执行器

## 这一层解决什么问题

**单一职责执行体**。子 Agent 只做自己的事 —— 不做路由、不做跨 Agent 事务。

每个子 Agent 可**独立发布、独立伸缩**。这是它与「主 Agent 的一种分支」的根本区别：如果子 Agent 只能在主 Agent 内部被调用，它就无法独立扩容，也无法被别的系统复用。

## 职责边界

| 本层做 | 本层不做 |
|---|---|
| 执行单一业务任务 | 路由（这是第 4 层的职责） |
| 声明所需槽位 | 跨 Agent 事务 |
| 产出任务结果 | 决定用哪个子 Agent |

## 企业如何改动这一层

**加一种子 Agent**：实现 `SubAgentExecutorPort` 或在编排侧注册子 Agent 定义。关键是**它不碰编排代码** —— 路由是配置驱动的。

**契约的两阶段设计值得注意**：

```java
// 派发立即返回句柄，不阻塞
SubAgentTaskHandle handle = subAgentExecutorPort.dispatch(request);
// 结果单独收取
SubAgentResult result = subAgentExecutorPort.awaitResult(handle.taskId(), Duration.ofSeconds(30));
// 超时可取消
subAgentExecutorPort.cancel(handle.taskId());
```

**为什么不是同步的**：`dispatch` 若阻塞到执行结束，调用方线程就没法在执行期间调用 `cancel` —— 取消能力形同虚设。分成两阶段后，「派发」与「等待」解耦，才支持超时、取消、并行收集。

**换执行方式**（进程内 → 独立容器 → 远程服务）：只换 `adapter` 实现。

## 常见坑

**坑 1：子 Agent 里做路由判断**

「我这个子 Agent 要不要转给另一个子 Agent」是路由，是第 4 层的事。子 Agent 里做路由判断会造成两套路由逻辑，且第 4 层无法知道实际走了哪条路。

**坑 2：子 Agent 之间直接调用**

子 Agent A 直接调子 Agent B，会形成隐藏的调用图 —— 编排层看到的依赖关系是错的，扩缩容与超时也就失效。**所有跨 Agent 调用都要经第 4 层。**

**坑 3：派发阻塞导致取消失效**

见上文。这是契约层面就防住的设计 —— 若你实现了一个同步的 `dispatch`，它与契约的意图相悖。

**坑 4：并行子任务没有隔离超时**

一个子 Agent 卡住会拖垮整批并行任务。每个并行任务都要有**独立的超时**，而不是共用一个整体超时。

**坑 5：把子 Agent 做成「万能 Agent」**

子 Agent 的价值在于单一职责。一个什么都做的子 Agent 无法独立伸缩，也无法给出一个有意义的质量指标 —— 因为它的效果取决于它承接了哪类问题。
