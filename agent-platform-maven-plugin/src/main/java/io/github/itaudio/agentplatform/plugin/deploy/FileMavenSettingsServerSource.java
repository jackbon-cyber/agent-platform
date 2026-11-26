package io.github.itaudio.agentplatform.plugin.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 从<b>本地构建配置</b>（{@code ~/.m2/settings.xml}）读取 {@code <server>} 条目的实现。
 *
 * <p><b>为什么自己解析 XML 而不用 Maven 的 {@code Settings}</b>：
 * {@code Settings} 是 Maven 运行期对象，由 Maven 注入到 Mojo 里；
 * 但凭据解析需要能脱离 Maven 运行时被<b>单元测试</b>驱动
 * （用真实的 settings.xml 文件喂给它）。因此这里用 JDK 自带的 DOM 解析，
 * 零 Maven 依赖 —— 解析规则也就与 Maven 的实现解耦，可被独立验证。
 *
 * <p><b>只读取 {@code <servers>} 段落的 {@code <server>} 条目</b> ——
 * 不会碰 {@code <profiles>} 里的其它配置。
 *
 * <p><b>凭据绝不外泄</b>：本类只在内存里持有密码，{@link #toString()} 不输出它。
 */
public final class FileMavenSettingsServerSource
        implements DeployCredentialResolver.MavenSettingsServerSource {

    /** settings.xml 路径；为 {@code null} 时表示「没有这个文件」。 */
    private final Path settingsPath;

    /**
     * 构造来源。
     *
     * @param settingsPath settings.xml 路径；可为 {@code null}
     */
    public FileMavenSettingsServerSource(Path settingsPath) {
        this.settingsPath = settingsPath;
    }

    @Override
    public Optional<MavenServerEntry> find(String serverId) {
        if (serverId == null || serverId.isBlank() || settingsPath == null) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(settingsPath)) {
            return Optional.empty();
        }
        try (InputStream input = Files.newInputStream(settingsPath)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // 关闭外部实体与 DTD —— settings.xml 是本地文件，但仍按不可信输入处理。
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Element root = builder.parse(input).getDocumentElement();

            NodeList servers = root.getElementsByTagName("servers");
            if (servers.getLength() == 0) {
                return Optional.empty();
            }
            NodeList serverNodes = servers.item(0).getChildNodes();
            for (int index = 0; index < serverNodes.getLength(); index++) {
                Node node = serverNodes.item(index);
                if (node.getNodeType() != Node.ELEMENT_NODE
                        || !"server".equals(node.getNodeName())) {
                    continue;
                }
                Element server = (Element) node;
                String id = childText(server, "id");
                if (!serverId.equals(id)) {
                    continue;
                }
                return Optional.of(new MavenServerEntry(
                        id, childText(server, "username"), childText(server, "password")));
            }
            return Optional.empty();
        } catch (IOException | javax.xml.parsers.ParserConfigurationException
                | org.xml.sax.SAXException exception) {
            // settings.xml 解析失败不是「凭据缺失」的同义词 ——
            // 但把它当作缺失处理更安全（不去猜凭据），且错误消息会指出文件位置。
            return Optional.empty();
        }
    }

    @Override
    public String location() {
        return settingsPath == null ? "（未确定 ~/.m2/settings.xml 位置）" : settingsPath.toString();
    }

    /**
     * 读取子元素的文本内容。
     *
     * @param parent 父元素
     * @param tagName 子元素名
     * @return 文本；不存在时返回 {@code null}
     */
    private static String childText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node node = children.item(index);
            if (node.getNodeType() == Node.ELEMENT_NODE && tagName.equals(node.getNodeName())) {
                return node.getTextContent();
            }
        }
        return null;
    }
}
