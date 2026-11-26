package io.github.itaudio.agentplatform.bi.app;

import io.github.itaudio.agentplatform.bi.ontology.BiOntology;
import io.github.itaudio.agentplatform.bi.ontology.BiOntologyLoader;
import io.github.itaudio.agentplatform.bi.ontology.BiOntologyValidator;
import io.github.itaudio.agentplatform.bi.ontology.BiOntologyValidator.PhysicalCatalog;
import io.github.itaudio.agentplatform.bi.query.ReadOnlyGuard;
import io.github.itaudio.agentplatform.bi.query.SemanticQueryResolver;
import io.github.itaudio.agentplatform.bi.query.SqlGenerator;
import io.github.itaudio.agentplatform.bi.semantic.OntologySemanticLayer;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import io.github.itaudio.agentplatform.bi.semantic.ValidationIssue;
import io.github.itaudio.agentplatform.bi.semantic.ValidationResult;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 智能问数应用的装配配置。
 *
 * <p><b>为什么装配集中在配置类里</b>：
 * 装配顺序本身是有语义的信息 —— 本体必须先加载并通过校验，
 * 语义层、解析器、生成器才谈得上建立。
 * 把这段顺序写进 {@code @Bean} 方法的依赖关系里，
 * 顺序就由容器保证，而不是靠「谁先被调用」。
 */
@Configuration
public class BiApplicationConfiguration {

    /** 本体资源目录 —— 默认取 classpath 内的本体定义。 */
    @Value("${bi.ontology-dir:classpath:ontology}")
    private String ontologyDirectory;

    /**
     * 物理目录 —— 本体校验时用来核对「实体映射指向的表与字段是否真实存在」。
     *
     * <p><b>为什么默认是「全盘接受」</b>：
     * 演示环境没有连数据库，拿不到真实的表结构。
     * 此时若把目录设为「权威」，所有实体映射都会被判为无效，应用根本起不来。
     * 「全盘接受」意味着**校验器不参与**该维度 ——
     * 而这必须显式表达，不能让使用者以为「实体映射已经被核对过」。
     *
     * @return 物理目录
     */
    @Bean
    public PhysicalCatalog physicalCatalog() {
        return PhysicalCatalog.acceptingAll();
    }

    /**
     * 装配本体加载器。
     *
     * <p><b>为什么显式建 bean 而不是直接 new</b>：
     * 加载器本身无状态，但它是<b>装配链的一环</b> ——
     * 显式注册让「装配顺序」在容器里可见，
     * 而不是散落在 {@code @Bean} 方法体里。
     *
     * @return 本体加载器
     */
    @Bean
    public BiOntologyLoader biOntologyLoader() {
        return new BiOntologyLoader();
    }

    /**
     * 装配本体。
     *
     * @param loader 本体加载器
     * @return 本体
     */
    @Bean
    public BiOntology biOntology(BiOntologyLoader loader) {
        return loader.load(resolveOntologyPath());
    }

    /**
     * 装配语义层。
     *
     * <p><b>为什么本体必须先过校验才建语义层</b>：
     * 一个未通过校验的本体建出的语义层，会在取数时以「查不到数据」的形式暴露 ——
     * 那时排查方向会指向数据源，而真正的病因在校验器早就能指出。
     * 校验不通过就**拒绝启动**，让错误发生在它真正发生的地方。
     *
     * @param ontology 本体
     * @param catalog  物理目录
     * @return 语义层
     */
    @Bean
    public SemanticLayer semanticLayer(BiOntology ontology, PhysicalCatalog catalog) {
        ValidationResult validation = new BiOntologyValidator().validate(ontology, catalog);
        if (!validation.valid()) {
            throw new IllegalStateException(
                    "本体校验未通过，拒绝启动: " + describeIssues(validation));
        }
        return new OntologySemanticLayer(ontology);
    }

    /**
     * 装配语义查询解析器。
     *
     * @param semanticLayer 语义层
     * @return 解析器
     */
    @Bean
    public SemanticQueryResolver semanticQueryResolver(SemanticLayer semanticLayer) {
        return new SemanticQueryResolver(semanticLayer);
    }

    /**
     * 装配 SQL 生成器。
     *
     * @param semanticLayer 语义层
     * @return 生成器
     */
    @Bean
    public SqlGenerator sqlGenerator(SemanticLayer semanticLayer) {
        return new SqlGenerator(semanticLayer);
    }

    /**
     * 装配只读护栏。
     *
     * @return 护栏
     */
    @Bean
    public ReadOnlyGuard readOnlyGuard() {
        return new ReadOnlyGuard();
    }

    /**
     * 把本体目录解析为路径。
     *
     * <p><b>为什么 classpath 前缀要特殊处理</b>：
     * 本体定义随 jar 打包，路径形如 {@code classpath:ontology}。
     * 直接当文件路径解析会得到一个不存在的相对路径。
     *
     * @return 本体目录路径
     */
    private Path resolveOntologyPath() {
        if (ontologyDirectory.startsWith("classpath:")) {
            String resourcePath = ontologyDirectory.substring("classpath:".length());
            java.net.URL resource = getClass().getClassLoader().getResource(resourcePath);
            if (resource == null) {
                throw new IllegalStateException(
                        "classpath 中找不到本体目录: " + resourcePath);
            }
            try {
                return Paths.get(resource.toURI());
            } catch (java.net.URISyntaxException e) {
                throw new IllegalStateException("本体目录路径无法解析: " + resource, e);
            }
        }
        return Paths.get(ontologyDirectory);
    }

    /**
     * 把校验问题渲染成可读的文本。
     *
     * @param validation 校验结果
     * @return 问题描述
     */
    private String describeIssues(ValidationResult validation) {
        StringBuilder builder = new StringBuilder();
        for (ValidationIssue issue : validation.issues()) {
            if (!builder.isEmpty()) {
                builder.append("; ");
            }
            builder.append(issue.describe());
        }
        return builder.isEmpty() ? "未知问题" : builder.toString();
    }
}
