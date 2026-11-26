package io.github.itaudio.agentplatform.adapter.eval.file;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件评估数据集适配器 —— 评估数据集端口的<b>生产实现</b>。
 *
 * <p><b>为什么是文件型而不是数据库型</b>：
 * 评估数据集的读取方是<b>离线评估任务</b>（CI / 定时任务），
 * 而非在线推理链路 ——
 * 文件型实现零依赖、可版本化（跟代码一起进 Git）、
 * 可被评审审阅，且不占用在线数据库资源。
 *
 * <p><b>文件格式</b>：一个目录下的若干 {@code *.jsonl} 文件，
 * 每个文件名为一个数据集版本（如 {@code v1.jsonl}），
 * 每行一条 JSON 样本。
 * 之所以选 JSONL 而不是 JSON 数组 ——
 * JSONL 可以<b>逐行流式读取</b>，
 * 万行级回归集不必整体载入内存。
 *
 * <p><b>「版本」来自文件名</b>：
 * 版本不是文件里的一个字段，而是文件名本身 ——
 * 这样「某版本数据集」就是一个可被单独取用的文件，
 * 而不是一个需要解析才能知道的内部标识。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FileEvalDatasetAdapter implements EvalDatasetPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EVAL_DATASET_FILE;

    /** 端口标识。 */
    public static final String PORT_ID = EvalDatasetPort.PORT_ID;

    /** 数据集文件扩展名。 */
    public static final String DATASET_FILE_SUFFIX = ".jsonl";

    /** 数据集目录。 */
    private final Path datasetDirectory;

    /**
     * 构造文件评估数据集适配器。
     *
     * @param datasetDirectory 数据集目录；不可为 {@code null}
     * @throws IllegalArgumentException 目录路径为空时抛出
     */
    public FileEvalDatasetAdapter(Path datasetDirectory) {
        if (datasetDirectory == null) {
            throw new IllegalArgumentException("数据集目录不能为空");
        }
        this.datasetDirectory = datasetDirectory;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    @Override
    public java.util.Optional<EvalDataset> load(String version) {
        String target = version == null || version.isBlank() ? currentVersion().orElse(null) : version.trim();
        if (target == null) {
            return java.util.Optional.empty();
        }
        Path file = datasetDirectory.resolve(target + DATASET_FILE_SUFFIX);
        if (!Files.isRegularFile(file)) {
            return java.util.Optional.empty();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            List<EvalSample> samples = new ArrayList<>(lines.size());
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                samples.add(parseSample(trimmed));
            }
            return java.util.Optional.of(new EvalDataset(target, samples));
        } catch (IOException exception) {
            throw new EvalDatasetException(
                    "文件评估数据集适配器 " + id() + " 读取数据集失败: " + file, exception);
        }
    }

    @Override
    public java.util.Optional<String> currentVersion() {
        List<String> available = versions();
        if (available.isEmpty()) {
            return java.util.Optional.empty();
        }
        // 当前版本取<b>版本号排序后的最后一个</b> ——
        // 版本号形如 v1 / v2 / v10，字典序与自然序在 v10 处会分叉，
        // 因此这里按「去掉前缀后的数字」比较，而不是直接用字符串比较。
        String latest = available.get(0);
        for (String candidate : available) {
            if (versionNumber(candidate) > versionNumber(latest)) {
                latest = candidate;
            }
        }
        return java.util.Optional.of(latest);
    }

    @Override
    public List<String> versions() {
        if (!Files.isDirectory(datasetDirectory)) {
            return List.of();
        }
        List<String> versions = new ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(datasetDirectory)) {
            files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(DATASET_FILE_SUFFIX))
                    .map(name -> name.substring(0, name.length() - DATASET_FILE_SUFFIX.length()))
                    .forEach(versions::add);
        } catch (IOException exception) {
            throw new EvalDatasetException(
                    "文件评估数据集适配器 " + id() + " 列出数据集版本失败: " + datasetDirectory,
                    exception);
        }
        versions.sort((left, right) -> Long.compare(versionNumber(left), versionNumber(right)));
        return List.copyOf(versions);
    }

    /**
     * 解析版本号中的数字部分。
     *
     * <p><b>为什么用数字比较而不是字符串比较</b>：
     * 版本号 v10 在字典序里排在 v2 <b>之前</b> ——
     * 「当前版本」取错会让新数据集永远不被选中。
     *
     * @param version 版本号
     * @return 数字部分；无法解析时返回 {@code 0}
     */
    private static long versionNumber(String version) {
        StringBuilder digits = new StringBuilder();
        for (int index = 0; index < version.length(); index++) {
            char character = version.charAt(index);
            if (Character.isDigit(character)) {
                digits.append(character);
            } else if (digits.length() > 0) {
                break;
            }
        }
        if (digits.length() == 0) {
            return 0L;
        }
        try {
            return Long.parseLong(digits.toString());
        } catch (NumberFormatException exception) {
            return 0L;
        }
    }

    /**
     * 解析一行 JSONL 样本。
     *
     * <p><b>为什么用轻量扫描而不是引入 JSON 库</b>：
     * 样本只有四个标量字段，引入 JSON 库会让依赖面扩大；
     * 而 JSONL 的格式约束简单，逐行解析足够。
     *
     * @param line JSONL 文本行
     * @return 评估样本
     * @throws EvalDatasetException 样本格式非法时抛出
     */
    private static EvalSample parseSample(String line) {
        String sampleId = readString(line, "id");
        String input = readString(line, "input");
        String expected = readString(line, "expected");
        if (sampleId == null || sampleId.isBlank()) {
            throw new EvalDatasetException("评估样本缺少 id 字段: " + line);
        }
        if (input == null) {
            throw new EvalDatasetException("评估样本缺少 input 字段: " + line);
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        String tag = readString(line, "tag");
        if (tag != null && !tag.isBlank()) {
            metadata.put("tag", tag);
        }
        return new EvalSample(sampleId, input, expected, metadata);
    }

    /**
     * 从 JSON 文本中读出第一个指定键的字符串值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 字符串值；未找到时返回 {@code null}
     */
    private static String readString(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int quoteStart = json.indexOf('"', colonIndex);
        if (quoteStart < 0) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        for (int index = quoteStart + 1; index < json.length(); index++) {
            char character = json.charAt(index);
            if (character == '\\' && index + 1 < json.length()) {
                value.append(json.charAt(index + 1));
                index++;
                continue;
            }
            if (character == '"') {
                return value.toString();
            }
            value.append(character);
        }
        return null;
    }
}
