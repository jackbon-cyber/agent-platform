# ADR-0006　`spi` 层的厂商 SDK 禁令由 Enforcer 强制

- **状态**：已采纳
- **日期**：2026-11-19
- **关联**：design.md D6；Maven Enforcer `banned-dependencies`；`SpiPurityTest`

## 背景

「`spi` 层不要依赖厂商 SDK」这是一条**约定**，但约定靠不住。现实中的破窗路径：

1. 某个端口需要传一个厂商特有的参数（例如 Kafka 的 `RecordMetadata`）→ 直接引用
2. 某个实现为了省事，在契约接口的方法签名里用了 `List<ConsumerRecord<...>>`
3. 通过传递依赖间接引入 —— 自己没写 import，但 Maven 依赖树里有

一旦破窗，抽象就失效了：换厂商时契约要改，改契约要改所有调用方。

## 选项

| 选项 | 说明 | 评价 |
|---|---|---|
| A. 靠 Code Review 与约定 | 零成本 | 必然会破窗 —— 破窗是无成本的，守窗是有成本的 |
| **B. 构建期 Enforcer + 字节码扫描双重强制** | 机制化 | **选定** |
| C. 只做 Code Review + 架构测试 | 部分强制 | 传递依赖与第三方 API 泄漏难以靠架构测试覆盖 |

## 决策

采纳 **B**，双重强制：

1. **构建期**：Maven Enforcer `banned-dependencies` 规则，禁止 `spi` / `spec` 依赖厂商 SDK —— 包括 `io.agentscope:*`、`org.springframework:*`、`org.apache.rocketmq:*`、`org.apache.kafka:*`、`com.alibaba.nacos:*` 等
2. **测试期**：`SpiPurityTest` 扫描 `.class` 文件的常量池，验证字节码里也没有厂商类型 —— 这一层专门防**传递依赖绕过**与**第三方 API 泄漏**（例如方法签名里出现 `org.springframework.data.domain.Page`）

## 理由

**这条必须由机制保证，不能靠约定。** 约定的失效不是「有人不守规矩」，而是「守规矩的成本高于破窗的成本」。Enforcer 让破窗变成**构建失败**——这时的成本足够高。

两层强制各有分工：Enforcer 拦的是**依赖树**，字节码扫描拦的是**类型泄漏**。只有 Enforcer 不够，因为一个厂商类型完全可能通过某个第三方库传递进来；而只有字节码扫描也不够，因为它拦不住「依赖了但没用到」的无害依赖 —— 而这类依赖虽然无害，却会在未来某个时刻被用到。

**这道禁令同时也是信创适配的前提**（见 ADR-0010）：只要契约层干净，换数据库、换消息队列、换向量库就只是换实现，不需要动契约。

## 代价

- 契约层必须自建一些「通用类型」来替代被禁的类型（例如用 `Map<String, Object>` 承载分页参数）—— 牺牲了一点类型安全
- 偶尔会出现「为了绕过禁令而做的抽象」略显别扭 —— 接受，这是有意的成本
- 需要维护一份禁入清单 —— 清单本身需要随厂商生态更新

## 验证方式

```bash
# 构建期
mvn -pl agent-platform-spi verify

# 字节码层（由测试自动执行）
mvn -pl agent-platform-spi test -Dtest=SpiPurityTest
```

新增厂商时，需同时更新 `pom.xml` 的 `bannedDependencies` 与 `SpiPurityTest` 的禁入前缀清单 —— 两处必须同步，漏一处就有绕过路径。
