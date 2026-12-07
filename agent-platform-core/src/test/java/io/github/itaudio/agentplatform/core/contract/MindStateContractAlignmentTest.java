package io.github.itaudio.agentplatform.core.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.mindstate.IntentReasoningPort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import io.github.itaudio.agentplatform.spi.mindstate.ReasonedIntent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 心智状态契约对齐守护 —— 校验「契约对齐文档 = 底座契约」。
 *
 * <p><b>它守住的是哪一侧</b>：
 * 底座构件未发布到公共仓库，应用侧无法依赖底座的 SPI 类 ——
 * 两边必须各写一份实现。两侧漂移的防线是<b>这份文档</b>：
 * 底座侧由本测试校验「文档描述的形态 = 底座真实形态」，
 * 应用侧由对应测试校验「文档描述的形态 = 应用真实形态」。
 * 两边合起来构成<b>双向校验</b>。
 *
 * <p><b>为什么直接读文档而不是读常量</b>：
 * 若断言的判据来自代码里的常量，测试就退化成「代码等于它自己」——
 * 那什么也守不住。判据必须来自<b>独立的第三方来源</b>，
 * 而这份文档正是那个来源：它是两侧实现者共同遵守的契约说明。
 *
 * <p><b>为什么不断言类型</b>：
 * {@code createdAt} 在底座是 {@code java.time.Instant}，在应用侧是毫秒 {@code long} ——
 * 两者语义等价（UTC 毫秒），但类型不同。
 * 断言类型会让「等价但不同形」成为违约项，
 * 而那恰恰是<b>有意为之</b>的差异。字段名与顺序才是真正的判据。
 */
class MindStateContractAlignmentTest {

    /** 契约对齐文档的相对路径。 */
    private static final String CONTRACT_PATH = "docs/contracts/mind-state-contract.md";

    /** 契约形态 JSON 块的标题。 */
    private static final String SHAPE_BLOCK_TITLE = "contract-shape";

    /** fenced 代码块匹配 —— 捕获语言标记与标题。 */
    private static final Pattern FENCED_BLOCK = Pattern.compile(
            "```(\\w*)\\s+(\\S+)\\s*\\R(.*?)```", Pattern.DOTALL);

    @Test
    @DisplayName("契约 对齐文档存在且含 contract-shape 块")
    void contractDocumentExistsWithShapeBlock() {
        String content = readContractDocument();

        assertThat(content)
                .as("契约对齐文档必须存在 —— 它是两侧实现者唯一的同步点")
                .isNotBlank();
        assertThat(extractShapeJson(content))
                .as("文档必须含标题为 %s 的 JSON 块 —— 守护测试据此抽取判据", SHAPE_BLOCK_TITLE)
                .isNotBlank();
    }

    @Test
    @DisplayName("契约 文档声明的心智状态字段与 MindStateRecord 逐项一致")
    void documentedRecordFieldsMatchRecordComponents() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        List<String> documented = readStringArray(shape, "mindStateRecordFields");
        List<String> actual = recordComponentNames(MindStateRecord.class);

        assertThat(documented)
                .as("文档声明的心智状态字段清单不能为空")
                .isNotEmpty();
        assertThat(actual)
                .as("反射取到的 record component 不能为空")
                .isNotEmpty();
        assertThat(documented)
                .as("文档声明的字段名与顺序必须与 MindStateRecord 逐字一致 —— "
                        + "字段名漂移会让应用侧读到不存在的值")
                .containsExactlyElementsOf(actual);
    }

    @Test
    @DisplayName("契约 文档声明的端口标识与三个 PORT_ID 常量一致")
    void documentedPortIdsMatchPortConstants() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        List<String> documented = readStringArray(shape, "portIds");

        assertThat(documented)
                .as("文档声明的端口标识必须与 SPI 契约的 PORT_ID 逐字一致")
                .containsExactly(
                        MindStatePort.PORT_ID,
                        ProvenancePort.PORT_ID,
                        IntentReasoningPort.PORT_ID);
    }

    @Test
    @DisplayName("契约 文档声明的维度与 MindStateDimension 各成员一致")
    void documentedDimensionsMatchEnumMembers() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        List<String> documented = readStringArray(shape, "dimensions");
        List<String> actual = new ArrayList<>();
        for (MindStateDimension dimension : MindStateDimension.values()) {
            actual.add(dimension.label());
        }

        assertThat(documented)
                .as("文档声明的维度标签必须与枚举成员逐字一致 —— "
                        + "维度是心智状态的组织轴，标签漂移会让两边存到不同的桶里")
                .containsExactlyElementsOf(actual);
    }

    @Test
    @DisplayName("契约 文档声明的意图字段与 ReasonedIntent 逐项一致")
    void documentedIntentFieldsMatchRecordComponents() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        List<String> documented = readStringArray(shape, "intentFields");
        List<String> actual = recordComponentNames(ReasonedIntent.class);

        assertThat(documented)
                .as("文档声明的意图字段清单不能为空")
                .isNotEmpty();
        assertThat(documented)
                .as("文档声明的意图字段名与顺序必须与 ReasonedIntent 逐字一致")
                .containsExactlyElementsOf(actual);
    }

    @Test
    @DisplayName("契约 文档声明的置信度区间与 SPI 契约一致")
    void documentedConfidenceRangeMatchesContract() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        List<Double> range = readDoubleArray(shape, "confidenceRange");

        assertThat(range)
                .as("置信度区间必须显式声明 —— 隐含的区间无法被文档校验")
                .hasSize(2);
        assertThat(range.get(0))
                .as("置信度下界必须是 0.0")
                .isEqualTo(0.0d);
        assertThat(range.get(1))
                .as("置信度上界必须是 1.0 —— 超过 1.0 的置信度是伪精确")
                .isEqualTo(1.0d);
    }

    @Test
    @DisplayName("契约 文档声明的治理闸要求与 SPI 契约一致")
    void documentedGovernanceFlagsMatchContract() {
        String content = readContractDocument();
        String shape = extractShapeJson(content);

        assertThat(readBoolean(shape, "provenanceBidirectional"))
                .as("溯源必须是双向映射 —— 单向映射让「这条判断凭什么成立」无从追溯")
                .isTrue();
        assertThat(readBoolean(shape, "timeTruncationRequired"))
                .as("时间截断是必需的 —— 未来的判断会污染按时间排序的推理")
                .isTrue();
        assertThat(readBoolean(shape, "intentBasisRequired"))
                .as("意图必须标注依据 —— 无依据的意图就是凭空猜测")
                .isTrue();
        assertThat(readBoolean(shape, "intentReasoningReturnsOptional"))
                .as("意图推理必须返回 Optional —— 冷启动时宁可无意图，不要编一个无依据的意图")
                .isTrue();
    }

    // ---- 工具方法 --------------------------------------------------------------------

    /**
     * 读取契约对齐文档。
     *
     * @return 文档内容
     */
    private static String readContractDocument() {
        Path path = locateContractDocument();
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("读取契约对齐文档失败: " + path, exception);
        }
    }

    /**
     * 定位契约对齐文档 —— 从当前目录向上找到含 {@code docs/contracts} 的那一层。
     *
     * <p><b>为什么不写死相对路径</b>：
     * Surefire 的工作目录在不同环境下可能不同
     * （模块目录、工程根、或 IDE 指定目录）。
     * 写死 {@code ../docs} 会在某些环境下读不到文件 ——
     * 而读不到文件时，失败信息会指向「文档不存在」，
     * 实则是路径错了。向上查找是这类文档守护的既有做法。
     *
     * @return 文档路径
     */
    private static Path locateContractDocument() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(CONTRACT_PATH);
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException(
                "未能定位契约对齐文档（向上未找到 " + CONTRACT_PATH + "）");
    }

    /**
     * 从文档中抽取标题为 {@code contract-shape} 的 JSON 块内容。
     *
     * @param content 文档全文
     * @return JSON 块内容
     */
    private static String extractShapeJson(String content) {
        Matcher matcher = FENCED_BLOCK.matcher(content);
        while (matcher.find()) {
            String title = matcher.group(2);
            if (SHAPE_BLOCK_TITLE.equals(title)) {
                return matcher.group(3);
            }
        }
        throw new IllegalStateException(
                "契约对齐文档缺少标题为 " + SHAPE_BLOCK_TITLE + " 的 fenced JSON 块");
    }

    /**
     * 从 JSON 文本中读取字符串数组。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 字符串列表
     */
    private static List<String> readStringArray(String json, String key) {
        Matcher matcher = Pattern.compile(
                "\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[([^\\]]*)]", Pattern.DOTALL).matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("契约形态 JSON 缺少数组字段: " + key);
        }
        List<String> values = new ArrayList<>();
        Matcher element = Pattern.compile("\"([^\"]*)\"").matcher(matcher.group(1));
        while (element.find()) {
            values.add(element.group(1));
        }
        return values;
    }

    /**
     * 从 JSON 文本中读取数值数组。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 数值列表
     */
    private static List<Double> readDoubleArray(String json, String key) {
        Matcher matcher = Pattern.compile(
                "\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[([^\\]]*)]", Pattern.DOTALL).matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("契约形态 JSON 缺少数组字段: " + key);
        }
        List<Double> values = new ArrayList<>();
        Matcher element = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(matcher.group(1));
        while (element.find()) {
            values.add(Double.valueOf(element.group(1)));
        }
        return values;
    }

    /**
     * 从 JSON 文本中读取布尔值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 布尔值
     */
    private static boolean readBoolean(String json, String key) {
        Matcher matcher = Pattern.compile(
                "\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)", Pattern.DOTALL).matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("契约形态 JSON 缺少布尔字段: " + key);
        }
        return Boolean.parseBoolean(matcher.group(1));
    }

    /**
     * 反射读取 record 的组件名清单 —— 保持声明顺序。
     *
     * @param recordType record 类型
     * @return 组件名列表
     */
    private static List<String> recordComponentNames(Class<?> recordType) {
        List<String> names = new ArrayList<>();
        for (java.lang.reflect.RecordComponent component : recordType.getRecordComponents()) {
            names.add(component.getName());
        }
        return names;
    }
}
