package com.sfc.ai.core.llm;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * OpenRouter 单个模型的归一化元数据。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OpenRouterModelMetadata {

    /**
     * OpenRouter 模型 ID
     */
    private String id;

    /**
     * 最大上下文长度（token），未知时为 null
     */
    private Integer contextLength;

    /**
     * 支持的输入模态
     */
    private List<String> inputModalities = new ArrayList<>();
}
