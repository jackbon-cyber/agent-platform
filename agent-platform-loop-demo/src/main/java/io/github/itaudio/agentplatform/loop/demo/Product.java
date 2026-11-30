package io.github.itaudio.agentplatform.loop.demo;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商品 —— 被测应用的领域对象。
 *
 * <p><b>为什么金额用 {@link BigDecimal}</b>：
 * 金额用 {@code double} 会出现 {@code 0.1 + 0.2 == 0.30000000000000004} 这类误差，
 * 而「折扣算错了」正是本应用要演示的缺陷类型之一 ——
 * 用 {@code double} 会让「缺陷」与「精度噪声」混在一起，
 * 复验时无法判断到底是修好了还是误差变小了。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 *
 * @param id       商品标识
 * @param name     商品名称
 * @param price    原价
 * @param tags     商品标签
 */
public record Product(String id, String name, BigDecimal price, List<String> tags) {

    /**
     * 构造商品 —— 标签列表冻结为不可变。
     *
     * @param id    商品标识
     * @param name  商品名称
     * @param price 原价
     * @param tags  商品标签；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public Product {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("商品标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("商品名称不能为空");
        }
        if (price == null) {
            throw new IllegalArgumentException("商品原价不能为空");
        }
        if (tags == null) {
            throw new IllegalArgumentException("商品标签不能为空");
        }
        tags = List.copyOf(tags);
    }
}
