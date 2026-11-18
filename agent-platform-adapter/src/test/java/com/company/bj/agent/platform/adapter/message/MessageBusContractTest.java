package com.company.bj.agent.platform.adapter.message;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.bj.agent.platform.adapter.contract.MessageBusContract;
import com.company.bj.agent.platform.adapter.message.file.FileMessageBus;
import com.company.bj.agent.platform.adapter.message.memory.InMemoryMessageBus;
import com.company.bj.agent.platform.spi.message.MessageBusPort;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 消息总线端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现（无论 RocketMQ、Kafka 还是别的）只需在本类的
 * {@link #implementations()} 里加一条 —— 它就自动受
 * {@link MessageBusContract} 的全部断言约束，
 * 不需要复制粘贴任何断言。
 *
 * <p><b>为什么用参数化而不是「每实现一个测试类」</b>：
 * 每实现一个测试类意味着断言会被复制 —— 复制出来的断言会漂移，
 * 就会出现「生产实现过了、降级实现没跑这条断言」这种无声缺口。
 * 参数化让「同一组断言」成为结构性事实。
 *
 * <p><b>为什么实现以工厂形式传入</b>：
 * 契约断言会先发布再订阅，若多个用例共用同一个实例，
 * 上一条用例残留的消息会让「订阅应返回空列表」这类断言变得不确定。
 * 传入工厂让每个用例都拿到<b>干净</b>实例。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MessageBusContractTest {

    /** 临时目录 —— 每个用例的落盘目录都建在它下面。 */
    @TempDir
    private Path temporaryDirectory;

    @ParameterizedTest(name = "消息总线契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部消息总线实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<MessageBusPort> busFactory) {
        MessageBusContract.verify(busFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        MessageBusContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    /**
     * 全部消息总线实现 —— 新增实现只需在这里加一条。
     *
     * <p>本方法<b>不是静态的</b>：文件型实现的落盘目录依赖
     * {@link TempDir} 注入的临时目录，静态上下文拿不到它。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.busFactory()));
    }

    /**
     * 全部消息总线实现条目 —— 参数化运行与清单级断言共用的<b>单一来源</b>。
     *
     * <p><b>为什么清单只写一份</b>：参数化运行器与「清单里必须有降级实现」
     * 这条断言若各写一份清单，两者会随时间漂移 ——
     * 新增实现时只改了一处，清单级断言就检查不到它。
     *
     * @return 实现条目清单
     */
    private List<MessageBusContract.Implementation> implementationEntries() {
        return List.of(
                new MessageBusContract.Implementation(
                        "InMemoryMessageBus（降级实现）",
                        (Supplier<MessageBusPort>) InMemoryMessageBus::new),
                new MessageBusContract.Implementation(
                        "FileMessageBus（生产实现）",
                        (Supplier<MessageBusPort>) () -> new FileMessageBus(
                                temporaryMessagesRoot())));
    }

    /**
     * 构造文件型实现的落盘目录。
     *
     * <p>每次调用都取一个新的子目录 ——
     * 否则不同用例之间会通过落盘目录互相看到对方的残留消息。
     *
     * @return 落盘目录
     */
    private Path temporaryMessagesRoot() {
        return temporaryDirectory.resolve(
                "messages-" + java.util.UUID.randomUUID());
    }
}
