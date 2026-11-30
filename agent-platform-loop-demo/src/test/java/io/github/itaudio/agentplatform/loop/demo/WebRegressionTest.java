package io.github.itaudio.agentplatform.loop.demo;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.loop.demo.ProductController.PriceView;
import io.github.itaudio.agentplatform.loop.demo.ProductController.ProductView;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * 端到端回归用例 —— 用<b>真实浏览器</b>驱动被测应用的 HTTP 端点。
 *
 * <p><b>为什么不用 MockMvc</b>：
 * 闭环要验证的是「一条用例变红 → 修复 → <b>原路径重跑</b> → 变绿」。
 * MockMvc 在进程内调用控制器，它测的是「控制器逻辑对不对」，
 * 不是「用例能不能跑通」——
 * 而闭环需要后者：一条能真正驱动浏览器的用例脚本，
 * 它同时也是「资产线」要沉淀为回归资产的载体。
 *
 * <p><b>为什么用真实浏览器而不是纯 HTTP 客户端</b>：
 * 闭环的「发现线」采集的取证材料里包含<b>页面快照与元素定位</b>——
 * 那是后续「资产沉淀」要复用的东西。
 * 纯 HTTP 客户端产不出这些。
 * 这里让浏览器真的把页面打开、渲染、读取文本，
 * 于是「取证」这一步拿到的东西与真实闭环一致。
 *
 * <p><b>为什么三条用例在缺陷修好前是红的</b>：
 * 与单元测试同理 ——
 * 若一开始就绿，闭环就没有可发现的问题，
 * 整条链路失去被验证的对象。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台的 Spring / Selenium 契约。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "demo.product.display-prefix=精选")
class WebRegressionTest {

    /** HTTP 客户端 —— 用于读取结构化响应。 */
    private static final RestTemplate REST = new RestTemplate();

    /** 真实浏览器驱动。 */
    private static WebDriver driver;

    /** 被测应用的本地端口。 */
    @LocalServerPort
    private int port;

    /**
     * 启动浏览器。
     *
     * <p><b>为什么静态字段</b>：
     * 浏览器启动耗时以秒计，
     * 每条用例各启一个会把整轮测试拖成分钟级 ——
     * 而四条用例共用一个只读会话完全安全。
     */
    @BeforeAll
    static void startBrowser() {
        // <b>为什么用假设而非直接失败</b>：
        // 浏览器不是本仓库的必需依赖 ——
        // 缺少浏览器时，「没有执行」比「执行了并失败」更诚实：
        // 后者会被误读成「代码坏了」，
        // 而前者配合可定位的说明消息，读者一眼能看出是环境缺失。
        Assumptions.assumeTrue(LocalChromeDriver.isAvailable(),
                () -> "浏览器环境不可用，跳过端到端回归用例：" + LocalChromeDriver.availabilityNote());
        driver = LocalChromeDriver.create();
    }

    /**
     * 退出浏览器。
     */
    @AfterAll
    static void stopBrowser() {
        if (driver != null) {
            driver.quit();
            driver = null;
        }
    }

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("正常路径：商品详情页展示配置的前缀与商品名")
    void productDetailShowsConfiguredPrefix() {
        String body = browse("/api/products/P-001");

        ProductView view = REST.getForObject(url("/api/products/P-001"), ProductView.class);

        assertThat(view).isNotNull();
        assertThat(view.id()).isEqualTo("P-001");
        assertThat(view.name())
                .as("缺陷三：配置键拼错 —— 页面前缀应是部署配置的「精选」")
                .startsWith("精选");
        assertThat(view.name()).contains("无线降噪耳机");
        assertThat(body).contains("无线降噪耳机");
    }

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("缺陷二：折扣价应基于原价打一次折扣")
    void discountedPriceIsBasedOnOriginalPrice() {
        browse("/api/products/P-001/price?discountRate=0.20");

        PriceView view = REST.getForObject(
                url("/api/products/P-001/price?discountRate=0.20"), PriceView.class);

        assertThat(view).isNotNull();
        assertThat(view.originalPrice()).isEqualByComparingTo("899.00");
        assertThat(view.discountedPrice())
                .as("缺陷二：折扣被打了两次 —— 应为 899.00 × 0.8 = 719.20")
                .isEqualByComparingTo("719.20");
    }

    @Test
    @Tag(LoopDefectTags.DEFECT_REPRO)
    @DisplayName("缺陷一：空列表求和应返回零而非服务端错误")
    void emptyListSumReturnsZero() {
        browse("/api/products/sum");

        // <b>为什么这里捕获异常再断言</b>：
        // 缺陷一的症状是服务端 500 —— 而 HTTP 客户端对 4xx/5xx 默认直接抛异常，
        // 于是测试会以「错误」而不是「断言失败」结束。
        // 但闭环采集的取证材料恰恰是<b>失败信息本身</b> ——
        // 异常堆栈是发现线最值钱的证据（它直接指出是哪一行、什么异常）。
        // 若把它变成一句「期望 200 实际 500」，证据的精度就被抹掉了。
        // 所以这里把异常<b>转成可读的断言消息</b>，而不是吞掉它。
        String failure = describeResponseFailure(url("/api/products/sum"));

        assertThat(failure)
                .as("空集合求和应返回零 —— 当前服务端直接报错，堆栈即为取证材料")
                .isNull();
    }

    @Test
    @DisplayName("业务事实：商品不存在时返回 404 而不是 500")
    void unknownProductReturnsNotFound() {
        browse("/api/products/P-999");

        HttpStatusCode status = statusOf(url("/api/products/P-999"));

        assertThat(status)
                .as("商品不存在是业务事实，应返回 404 而非 500")
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    /**
     * 取某端点的状态码 —— 不因 4xx/5xx 抛异常。
     *
     * <p><b>为什么不用默认的 RestTemplate</b>：
     * 默认的错误处理器对 4xx/5xx 直接抛异常，
     * 而「商品不存在返回 404」正是要被断言的<b>预期行为</b>，
     * 不该以异常形式出现。
     *
     * @param url 端点完整 URL
     * @return 状态码
     */
    private HttpStatusCode statusOf(String url) {
        try {
            return REST.getForEntity(url, String.class).getStatusCode();
        } catch (HttpStatusCodeException exception) {
            return exception.getStatusCode();
        }
    }

    /**
     * 描述某端点的调用失败 —— 成功时返回 {@code null}。
     *
     * <p><b>为什么失败信息要带 HTTP 状态与响应体</b>：
     * 闭环的「取证」要让人能据此定位问题。
     * 只说「请求失败」等于没说；
     * 「500 + 响应体」才指向了「是服务端炸了，还是业务返回了错误码」。
     *
     * @param url 端点完整 URL
     * @return 失败描述；调用成功时返回 {@code null}
     */
    private String describeResponseFailure(String url) {
        try {
            String body = REST.getForObject(url, String.class);
            return "HTTP 调用成功但结果不符合预期，响应体: " + body;
        } catch (HttpStatusCodeException exception) {
            return "HTTP " + exception.getStatusCode().value()
                    + " 响应体: " + exception.getResponseBodyAsString();
        } catch (RestClientException exception) {
            return "调用异常: " + exception.getMessage();
        }
    }

    /**
     * 用浏览器打开端点 —— 让「发现线」拿到真实页面快照。
     *
     * @param path 端点路径（含查询串）
     * @return 页面源码
     */
    private String browse(String path) {
        driver.get(url(path));
        return driver.getPageSource();
    }

    /**
     * 拼出端点的完整 URL。
     *
     * @param path 端点路径
     * @return 完整 URL
     */
    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
