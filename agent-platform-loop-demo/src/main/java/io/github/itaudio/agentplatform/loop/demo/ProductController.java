package io.github.itaudio.agentplatform.loop.demo;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品控制器 —— 被测应用的 HTTP 端点。
 *
 * <p><b>为什么端点要少而明确</b>：
 * 闭环要沉淀的是<b>可重跑的回归用例</b>，
 * 而用例的价值在于「路径明确、断言明确」。
 * 端点一多，用例就要挑，挑多了就容易挑到与缺陷无关的路径上。
 * 这里只有两条：一条正常路径、一条踩到缺陷的路径。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与 Spring 的 Web 注解。
 */
@RestController
@RequestMapping("/api/products")
public class ProductController {

    /** 商品服务。 */
    private final ProductService productService;

    /**
     * 以商品服务构造控制器。
     *
     * @param productService 商品服务；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public ProductController(ProductService productService) {
        if (productService == null) {
            throw new IllegalArgumentException("商品服务不能为空");
        }
        this.productService = productService;
    }

    /**
     * 查询商品 —— 正常路径。
     *
     * @param id 商品标识
     * @return 商品视图
     */
    @GetMapping("/{id}")
    public ProductView findById(@PathVariable("id") String id) {
        Product product = productService.findById(id);
        return new ProductView(
                product.id(),
                productService.displayName(product),
                product.price(),
                product.tags());
    }

    /**
     * 计算折扣价 —— 踩到「缺陷二」的路径。
     *
     * @param id           商品标识
     * @param discountRate 折扣率；缺省为 0.1
     * @return 折扣后价格
     */
    @GetMapping("/{id}/price")
    public PriceView discountedPrice(
            @PathVariable("id") String id,
            @RequestParam(value = "discountRate", defaultValue = "0.1") BigDecimal discountRate) {
        Product product = productService.findById(id);
        return new PriceView(
                product.id(),
                product.price(),
                productService.discountedPrice(product, discountRate),
                discountRate);
    }

    /**
     * 汇总价格 —— 踩到「缺陷一」的路径（传空列表触发）。
     *
     * @param ids 商品标识列表；缺省为空列表
     * @return 价格合计
     */
    @GetMapping("/sum")
    public TotalView sumPrices(@RequestParam(value = "ids", required = false) List<String> ids) {
        List<String> resolved = ids == null ? List.of() : ids;
        List<Product> products = resolved.stream().map(productService::findById).toList();
        return new TotalView(resolved.size(), productService.sumPrices(products));
    }

    /**
     * 商品不存在时返回 404 —— 业务事实要与代码缺陷（500）区分开。
     *
     * @param exception 商品不存在异常
     * @return 错误响应
     */
    @ExceptionHandler(ProductNotFoundException.class)
    public ResponseEntity<ErrorView> handleNotFound(ProductNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorView("PRODUCT_NOT_FOUND", exception.getMessage()));
    }

    /**
     * 商品视图 —— 对外返回结构。
     *
     * @param id       商品标识
     * @param name     展示名称
     * @param price    原价
     * @param tags     商品标签
     */
    public record ProductView(String id, String name, BigDecimal price, List<String> tags) {
    }

    /**
     * 价格视图 —— 对外返回结构。
     *
     * @param id           商品标识
     * @param originalPrice 原价
     * @param discountedPrice 折扣后价格
     * @param discountRate 折扣率
     */
    public record PriceView(String id, BigDecimal originalPrice,
                            BigDecimal discountedPrice, BigDecimal discountRate) {
    }

    /**
     * 合计视图 —— 对外返回结构。
     *
     * @param count 商品数量
     * @param total 价格合计
     */
    public record TotalView(int count, BigDecimal total) {
    }

    /**
     * 错误视图 —— 对外返回结构。
     *
     * @param code    错误码
     * @param message 错误消息
     */
    public record ErrorView(String code, String message) {
    }
}
