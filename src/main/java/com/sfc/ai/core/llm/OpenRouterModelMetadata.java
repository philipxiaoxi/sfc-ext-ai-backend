package com.sfc.ai.core.llm;

import com.sfc.ai.constant.MediaModality;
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
     * 模型支持的输入模态标识列表，对应 OpenRouter 的 {@code architecture.input_modalities}。
     *
     * <p>已知取值见 {@link MediaModality}，例如 {@link MediaModality#IMAGE}；
     * 未知取值按原字符串保留。</p>
     */
    private List<String> inputModalities = new ArrayList<>();
}
