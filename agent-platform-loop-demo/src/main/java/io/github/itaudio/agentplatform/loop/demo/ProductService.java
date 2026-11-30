package io.github.itaudio.agentplatform.loop.demo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 商品服务 —— 被测应用的业务逻辑，<b>内含三处刻意保留的缺陷</b>。
 *
 * <p><b>为什么缺陷要写在业务代码里而不是用开关控制</b>：
 * 闭环验证的是「用例红了 → AI 修代码 → 复验变绿」。
 * 若缺陷由开关控制，AI 的「修复」就退化成「把开关关掉」——
 * 那样验证的是开关状态，不是代码正确性。
 * 真实缺陷才有内容：复验要重跑<b>同一条路径</b>，
 * 而修复要真的改掉那行错的逻辑。
 *
 * <p><b>三处缺陷的设计意图</b>：
 * <ul>
 *   <li><b>缺陷一（空指针）</b>：{@link #sumPrices(List)}
 *       对空列表直接取首元素 ——
 *       症状是 500 而非 400，属于「代码缺陷」分类；</li>
 *   <li><b>缺陷二（折扣基数错）</b>：{@link #discountedPrice(Product, BigDecimal)}
 *       用折后价当折扣基数 ——
 *       症状是「结果不对但不报错」，是最难被发现的类型；</li>
 *   <li><b>缺陷三（配置键拼错）</b>：{@link #displayName(Product)}
 *       读的是拼错的配置键 ——
 *       症状是「配了但不生效」，属于「配置异常」分类，
 *       正是闭环用来演示「分类决定分流」的场景。</li>
 * </ul>
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与 Spring 的 {@code @Service} / {@code @Value}。
 */
@Service
public class ProductService {

    /** 商品目录 —— 标识 → 商品。 */
    private final Map<String, Product> catalog = new LinkedHashMap<>();

    /** 展示名前缀 —— 来自配置。 */
    private final String displayPrefix;

    /**
     * 以展示名前缀构造服务。
     *
     * @param displayPrefix 展示名前缀；不可为空白
     * @throws IllegalArgumentException 前缀为空白时抛出
     */
    public ProductService(
            @Value("${demo.product.display-prefix-typo:默认商品}") String displayPrefix) {
        if (displayPrefix == null || displayPrefix.isBlank()) {
            throw new IllegalArgumentException("展示名前缀不能为空");
        }
        this.displayPrefix = displayPrefix;
        catalog.put("P-001", new Product(
                "P-001", "无线降噪耳机", new BigDecimal("899.00"), List.of("audio", "wireless")));
        catalog.put("P-002", new Product(
                "P-002", "人体工学椅", new BigDecimal("1299.00"), List.of("furniture", "ergonomic")));
        catalog.put("P-003", new Product(
                "P-003", "机械键盘", new BigDecimal("499.00"), List.of("peripheral", "input")));
    }

    /**
     * 按标识查询商品。
     *
     * @param id 商品标识；不可为空白
     * @return 商品
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws ProductNotFoundException 商品不存在时抛出
     */
    public Product findById(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("商品标识不能为空");
        }
        Product product = catalog.get(id.trim());
        if (product == null) {
            throw new ProductNotFoundException("商品不存在: " + id);
        }
        return product;
    }

    /**
     * 列出全部商品的标识。
     *
     * @return 商品标识列表；空目录时返回空列表
     */
    public List<String> listIds() {
        return List.copyOf(catalog.keySet());
    }

    /**
     * 汇总一组商品的价格。
     *
     * <p><b>缺陷一</b>：对空列表直接取首元素。
     * 空集合的求和语义是「零」，不是「异常」——
     * 这条缺陷让「空列表」这一常见输入直接 500，
     * 属于最典型的空指针型代码缺陷。
     *
     * @param products 待汇总的商品列表
     * @return 价格合计
     */
    public BigDecimal sumPrices(List<Product> products) {
        // 缺陷一：未处理空列表 —— 直接取首元素会抛 IndexOutOfBoundsException。
        BigDecimal total = products.get(0).price();
        for (Product product : products) {
            total = total.add(product.price());
        }
        return total;
    }

    /**
     * 计算折扣后的价格。
     *
     * <p><b>缺陷二</b>：用「原价 × (1 - 折扣率)」之后又拿结果当基数再乘一次折扣率。
     * 结果是「折扣被打了两折」——
     * <b>不报错、但结果错</b>，是最难被发现的缺陷类型。
     *
     * @param product      商品
     * @param discountRate 折扣率；0 表示不打折
     * @return 折扣后价格
     */
    public BigDecimal discountedPrice(Product product, BigDecimal discountRate) {
        BigDecimal original = product.price();
        BigDecimal once = original.multiply(BigDecimal.ONE.subtract(discountRate));
        // 缺陷二：把已打折的结果再乘一次折扣率 —— 折扣被打了两折。
        return once.multiply(BigDecimal.ONE.subtract(discountRate))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 返回商品的展示名称。
     *
     * <p><b>缺陷三</b>：读的是<b>拼错的配置键</b>。
     * 部署时配的是 {@code demo.product.display-prefix}，
     * 而构造器读的是 {@code demo.product.display-prefix-typo} ——
     * 于是永远取到默认值，「配置改了但不生效」。
     *
     * <p><b>为什么这条缺陷最贴近真实</b>：
     * 它不报错、不崩溃，只是<b>静默地</b>用错值。
     * 修复它需要改的是配置键的字面量 ——
     * 这正是闭环「取证 → 定位 → 修复」最典型的一类改动。
     *
     * @param product 商品
     * @return 展示名称
     */
    public String displayName(Product product) {
        // 缺陷三：沿用构造器里那个拼错的键 —— 配置改了但不生效。
        return displayPrefix + " · " + product.name();
    }

    /**
     * 返回配置里的展示名前缀。
     *
     * @return 展示名前缀
     */
    public String displayPrefix() {
        return displayPrefix;
    }
}
