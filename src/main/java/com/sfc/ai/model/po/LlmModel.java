package com.sfc.ai.model.po;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.convert.StringListJsonConverter;
import com.sfc.cloud.data.model.SfcAuditModel;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 模型
 */
@Getter
@Setter
@Entity
@Table(indexes = {
        @Index(name = "idx_llm_model_llm_provider_id", columnList = "llmProviderId")
})
public class LlmModel extends SfcAuditModel {

    /**
     * 关联的提供商 ID
     */
    private Long llmProviderId;

    /**
     * 模型标识
     */
    private String modelId;

    /**
     * 最大上下文长度
     */
    private Integer contextLength;

    /**
     * 思考模式
     */
    private String reasoningEffect;

    /**
     * 是否启用思考模式(预留参数)
     */
    private Boolean enableThinking;

    /**
     * 模型支持的输入模态标识列表，按 JSON 数组存储。
     *
     * <p>已知取值见 {@link MediaModality}，例如 {@link MediaModality#IMAGE}；
     * 未知取值按原字符串保留。</p>
     */
    @Convert(converter = StringListJsonConverter.class)
    @Column(columnDefinition = "text")
    private List<String> inputModalities;

    /**
     * 实体从数据库加载后将历史 NULL 值归一为空数组。
     */
    @PostLoad
    void normalizeInputModalitiesAfterLoad() {
        if (inputModalities == null) {
            inputModalities = new ArrayList<>();
        }
    }
}
