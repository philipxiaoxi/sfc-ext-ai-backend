package com.sfc.ai.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 获取 LLM 提供商模型列表的响应结果。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LlmModelDiscoveryResultVo {

    /**
     * 模型列表
     */
    private List<LlmModelDiscoveryItemVo> models = new ArrayList<>();

    /**
     * 本次是否有可用的 OpenRouter 模型元数据
     */
    private boolean openRouterAvailable;

    /**
     * OpenRouter 元数据不可用时的降级提示
     */
    private String metadataWarning;
}
