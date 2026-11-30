package io.github.itaudio.agentplatform.loop.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 商品服务的业务测试 —— <b>三条用例分别钉住三处缺陷</b>。
 *
 * <p><b>为什么这些用例在缺陷修好前是红的</b>：
 * 闭环的「发现线」需要一条<b>真实会红</b>的用例。
 * 若用例一开始就绿，闭环就没有可发现的问题，
 * 后面整条链路（取证 → 提单 → 修复 → 复验）都失去被验证的对象。
 * 所以这三条用例<b>预期失败</b> ——
 * 失败信息（断言差异 / 异常类型）就是闭环要采集的取证材料。
 *
 * <p><b>为什么三条缺陷要覆盖三种失败形态</b>：
 * <ul>
 *   <li>缺陷一 → <b>抛异常</b>（500）：症状明显，最容易发现；</li>
 *   <li>缺陷二 → <b>值不对但不报错</b>：最难发现，闭环的价值最大；</li>
 *   <li>缺陷三 → <b>配置不生效</b>：属于配置异常分类，不应消耗研发排期。</li>
 * </ul>
 */
class ProductServiceTest {

    /** 被测服务 —— 用默认前缀构造，绕开 Spring 容器。 */
    private final ProductService productService = new ProductService("精选");

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("空列表时求和应返回零而非抛异常")
    void emptyListSumShouldReturnZero() {
        // 缺陷一：当前实现对空列表取首元素，抛 IndexOutOfBoundsException。
        assertThat(productService.sumPrices(List.of()))
                .as("空集合的求和语义是零 —— 抛异常是缺陷")
                .isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("折扣计算应基于原价")
    void discountShouldBeBasedOnOriginalPrice() {
        Product product = productService.findById("P-001");

        BigDecimal discounted = productService.discountedPrice(product, new BigDecimal("0.20"));

        // 899.00 打八折 = 719.20；当前实现又乘了一次 0.8，得 575.36。
        assertThat(discounted)
                .as("折扣只能基于原价打一次 —— 重复折算是缺陷")
                .isEqualByComparingTo(new BigDecimal("719.20"));
    }

    @Test
    @DisplayName("正常路径：按标识查询商品返回完整信息")
    void findByIdReturnsProduct() {
        Product product = productService.findById("P-002");

        assertThat(product.id()).isEqualTo("P-002");
        assertThat(product.name()).isEqualTo("人体工学椅");
        assertThat(product.price()).isEqualByComparingTo(new BigDecimal("1299.00"));
    }

    @Test
    @DisplayName("商品不存在时抛出可识别的业务异常")
    void unknownProductThrowsBusinessException() {
        assertThatThrownBy(() -> productService.findById("P-999"))
                .isInstanceOf(ProductNotFoundException.class)
                .hasMessageContaining("P-999");
    }
}
