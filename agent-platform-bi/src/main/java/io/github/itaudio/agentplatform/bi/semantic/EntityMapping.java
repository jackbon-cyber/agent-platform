package io.github.itaudio.agentplatform.bi.semantic;

import java.util.List;

/**
 * 实体映射 —— 业务实体到物理表与字段的映射。
 *
 * <p><b>为什么映射必须指向存在的物理表与字段</b>：
 * 映射是「业务名 → SQL 标识」的唯一翻译处。
 * 若映射指向不存在的字段，错误会一路漂到数据库执行阶段才暴露 ——
 * 而那时的报错（"column xyz does not exist"）既没有业务语义，
 * 也无法定位到是哪条本体定义写错了。
 * 把这条检查放在本体校验期，错误信息才能同时说清
 * 「哪个实体」「哪个字段」「哪张表」。
 *
 * @param entityId    实体标识；不可为空白
 * @param name        实体显示名；不可为空白
 * @param subjectDomain 所属主题域；不可为空白
 * @param sourceTable 映射到的物理表；不可为空白
 * @param sourceFields 映射到的物理字段；不可为空（至少一个）
 * @param deprecated  是否已废弃
 */
public record EntityMapping(
        String entityId,
        String name,
        String subjectDomain,
        String sourceTable,
        List<String> sourceFields,
        boolean deprecated) {

    /**
     * 规范化构造：校验必填项并冻结集合。
     *
     * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
     */
    public EntityMapping {
        if (entityId == null || entityId.isBlank()) {
            throw new IllegalArgumentException("实体标识不能为空");
        }
        entityId = entityId.trim();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("实体显示名不能为空");
        }
        name = name.trim();
        if (subjectDomain == null || subjectDomain.isBlank()) {
            throw new IllegalArgumentException("实体所属主题域不能为空");
        }
        subjectDomain = subjectDomain.trim();
        if (sourceTable == null || sourceTable.isBlank()) {
            throw new IllegalArgumentException("实体映射的物理表不能为空");
        }
        sourceTable = sourceTable.trim();
        if (sourceFields == null || sourceFields.isEmpty()) {
            throw new IllegalArgumentException("实体映射的物理字段不能为空");
        }
        sourceFields = List.copyOf(sourceFields);
    }
}
