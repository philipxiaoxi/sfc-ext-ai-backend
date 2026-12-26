package com.sfc.ai.model.convert;

import com.fasterxml.jackson.databind.JsonNode;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.ArrayList;
import java.util.List;

/**
 * 字符串列表与数据库 TEXT JSON 数组之间的 JPA 转换器。
 * <p>
 * 保留未知模态值；历史畸形文本不抛异常，而是作为单个原始值保留，避免查询失败。
 */
@Converter
public class StringListJsonConverter implements AttributeConverter<List<String>, String> {

    /**
     * 将字符串列表转换为 JSON 数组文本。
     *
     * @param attribute 字符串列表
     * @return JSON 数组文本；入参为 null 时返回 null
     */
    @Override
    public String convertToDatabaseColumn(List<String> attribute) {
        if (attribute == null) {
            return null;
        }
        try {
            return SfcMapperHolder.mapper.writeValueAsString(attribute);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法序列化字符串列表", e);
        }
    }

    /**
     * 将数据库文本恢复为字符串列表。
     *
     * @param dbData 数据库文本，可能为 null、JSON 数组或历史畸形值
     * @return 可变的字符串列表
     */
    @Override
    public List<String> convertToEntityAttribute(String dbData) {
        List<String> result = new ArrayList<>();
        if (!SfcStringUtils.hasText(dbData)) {
            return result;
        }
        try {
            JsonNode root = SfcMapperHolder.mapper.readTree(dbData);
            if (root != null && root.isArray()) {
                for (JsonNode node : root) {
                    if (node != null && !node.isNull()) {
                        result.add(node.asText());
                    }
                }
                return result;
            }
        } catch (Exception ignored) {
            // 无法解析的历史文本按原样保留为未知值
        }
        result.add(dbData);
        return result;
    }
}
