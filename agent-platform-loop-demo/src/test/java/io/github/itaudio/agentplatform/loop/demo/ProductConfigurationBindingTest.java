package io.github.itaudio.agentplatform.loop.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

/**
 * 配置绑定测试 —— 钉住「缺陷三：配置改了不生效」。
 *
 * <p><b>为什么这条用例必须走 Spring 容器</b>：
 * 缺陷三的本质是<b>配置键拼错</b>——
 * 部署侧配的是 {@code demo.product.display-prefix}，
 * 而服务读的是 {@code demo.product.display-prefix-typo}。
 * 纯单元测试直接 {@code new ProductService("精选")}，
 * 绕开了配置绑定 —— 缺陷被绕过，用例自然绿，
 * 于是这条用例<b>什么都没验证</b>。
 *
 * <p><b>一个「永远绿」的用例比没有用例更糟</b>：
 * 它会让人以为「缺陷三已经被覆盖」，
 * 而闭环的发现线读到绿色结果就以为没问题 ——
 * 那就是「看起来在跑但什么都没发现」。
 * 所以这条用例必须真正经过容器。
 *
 * <p><b>为什么断言的是「前缀应当等于配置值」</b>：
 * 断言必须是<b>可判定的</b>：
 * 「页面显示的名字对不对」是主观的，
 * 「服务读到的前缀与部署配的前缀是否一致」是客观的 ——
 * 修复后这条断言会由红转绿，正是闭环复验需要的信号。
 */
@SpringBootTest
@TestPropertySource(properties = {
        "demo.product.display-prefix=精选"
})
class ProductConfigurationBindingTest {

    /** 被测服务 —— 由容器注入，配置已经过绑定。 */
    @Autowired
    private ProductService productService;

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("名称前缀应来自部署配置 —— 读错配置键会让配置静默失效")
    void displayPrefixShouldComeFromDeploymentConfiguration() {
        assertThat(productService.displayPrefix())
                .as("部署侧配了「精选」，服务读的是拼错的键 —— 读到的应是默认值「默认商品」")
                .isEqualTo("精选");
    }

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("商品展示名应带上配置的前缀")
    void displayNameShouldCarryConfiguredPrefix() {
        Product product = productService.findById("P-001");

        assertThat(productService.displayName(product))
                .as("展示名应使用部署配置的前缀")
                .startsWith("精选");
    }
}
