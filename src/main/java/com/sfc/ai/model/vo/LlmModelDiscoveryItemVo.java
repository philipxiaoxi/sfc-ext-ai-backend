package com.sfc.ai.model.vo;

import com.sfc.ai.constant.MediaModality;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型发现结果中的单个模型条目。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LlmModelDiscoveryItemVo {

    /**
     * 提供商返回的模型标识
     */
    private String modelId;

    /**
     * 最大上下文长度（token），未知时为 null
     */
    private Integer contextLength;

    /**
     * 模型支持的输入模态标识列表，已知取值见 {@link MediaModality}，未知时为空数组
     */
    private List<String> inputModalities = new ArrayList<>();

    /**
     * 是否匹配到 OpenRouter 模型元数据
     */
    private boolean metadataMatched;
}
