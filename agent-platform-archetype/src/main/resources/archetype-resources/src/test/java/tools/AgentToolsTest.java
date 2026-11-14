package ${packageName}.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 业务工具类骨架的单元测试。
 *
 * <p>它保证「生成出来的工程<b>直接就有测试可跑</b>」——
 * 这是「生成结果可通过标准构建命令完成编译与测试」这条要求的最小证明。
 */
class AgentToolsTest {

    @Test
    @DisplayName("按订单标识查询订单返回带订单标识的结果")
    void queryOrderReturnsTheOrderId() {
        AgentTools tools = new AgentTools();

        String result = tools.queryOrder("ORDER-1", false);

        assertThat(result).contains("ORDER-1");
    }

    @Test
    @DisplayName("开启详情字段时返回扩展信息")
    void queryOrderReturnsDetailsWhenVerbose() {
        AgentTools tools = new AgentTools();

        String result = tools.queryOrder("ORDER-2", true);

        assertThat(result).contains("ORDER-2").contains("status");
    }

    @Test
    @DisplayName("订单标识为空时给出可诊断的错误")
    void queryOrderRejectsBlankOrderId() {
        AgentTools tools = new AgentTools();

        assertThatThrownBy(() -> tools.queryOrder(" ", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("订单标识");
    }
}
