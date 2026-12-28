package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.common.exception.SfcJsonException;

import java.util.Collection;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 模型及适配器的媒体输入能力校验。
 *
 * <p>模型声明的 {@code inputModalities} 与适配器实际序列化能力必须同时支持目标模态。</p>
 */
public class MediaCapabilitySupport {

    /**
     * 判断模型和适配器是否同时支持指定媒体模态。
     *
     * @param model    模型配置
     * @param adapter  当前适配器
     * @param modality 媒体模态
     * @return 同时支持时为 true
     */
    public boolean supports(LlmModel model, LlmChatAdapter adapter, MediaModality modality) {
        if (model == null || adapter == null || modality == null) {
            return false;
        }
        boolean declared = model.getInputModalities() != null
                && model.getInputModalities().stream()
                .filter(Objects::nonNull)
                .anyMatch(value -> value.trim().equalsIgnoreCase(modality.getValue()));
        return declared && adapter.supportsInputModality(modality.getValue());
    }

    /**
     * 校验显式请求附带的媒体均被当前模型与适配器支持。
     *
     * @param model      模型配置
     * @param adapter    当前适配器
     * @param modalities 本次新附带的媒体模态
     * @throws SfcJsonException 有不支持的类型时抛出
     */
    public void validateExplicitMedia(LlmModel model, LlmChatAdapter adapter,
                                      Collection<MediaModality> modalities) {
        String unsupported = modalities.stream()
                .filter(modality -> !supports(model, adapter, modality))
                .map(MediaModality::getDisplayName)
                .distinct()
                .collect(Collectors.joining("、"));
        if (!unsupported.isEmpty()) {
            throw new SfcJsonException(400, "当前模型不支持" + unsupported + "输入，请选择支持该输入的模型");
        }
    }

    /**
     * 校验当前会话活动上下文中的媒体都能被新选择的模型与适配器继续接收。
     *
     * @param model      新模型配置
     * @param adapter    新适配器
     * @param modalities 活动上下文已包含的媒体模态
     * @throws SfcJsonException 有不支持的类型时抛出
     */
    public void validateActiveContext(LlmModel model, LlmChatAdapter adapter,
                                      Collection<MediaModality> modalities) {
        String unsupported = modalities.stream()
                .filter(modality -> !supports(model, adapter, modality))
                .map(MediaModality::getDisplayName)
                .distinct()
                .collect(Collectors.joining("、"));
        if (!unsupported.isEmpty()) {
            throw new SfcJsonException(400, "当前会话的上下文中包含" + unsupported
                    + "，无法使用不支持该输入的模型继续对话；请选择支持" + unsupported + "的模型或新开会话");
        }
    }
}
