package com.sfc.ai.core;

import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.core.adapter.LlmChatAdapterRegistry;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.service.LlmModelService;
import com.sfc.ai.service.LlmProviderService;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.UserPrincipal;
import lombok.RequiredArgsConstructor;

/**
 * LLM 解析器。
 * <p>
 * 把 {@code modelId} 解析为 {@code model → provider → adapter} 三元组，
 * 并在内部完成登录态、模型与提供商存在性及访问权校验。
 * 校验失败时抛出 {@link SfcJsonException}，由调用方决定如何向 channel 解释。
 */
@RequiredArgsConstructor
public class LlmResolver {

    private final LlmModelService llmModelService;
    private final LlmProviderService llmProviderService;
    private final LlmChatAdapterRegistry adapterRegistry;

    /**
     * 解析模型并校验访问权限，返回三元组上下文。
     * 仅允许已登录用户调用公共（uid=0）或本人私有的模型与提供商。
     *
     * @param modelId 模型 ID
     * @param caller  当前用户，未登录时为 null 并拒绝访问
     * @return LLM 调用上下文
     * @throws SfcJsonException 未登录 / 模型不存在 / 无权访问 / 提供商不存在时抛出
     */
    public LlmContext resolve(Long modelId, UserPrincipal caller) {
        if (caller == null || caller.getId() == null) {
            throw new SfcJsonException("请先登录后使用 AI 模型");
        }

        LlmModel model = llmModelService.findById(modelId);
        if (model == null) {
            throw new SfcJsonException("模型不存在");
        }

        Long callerId = caller.getId();
        Long modelUid = model.getUid();
        if (modelUid != null && modelUid != SfcUserConstants.PUBLIC_USER_ID && !modelUid.equals(callerId)) {
            throw new SfcJsonException("无权访问该模型");
        }

        LlmProvider provider = llmProviderService.findById(model.getLlmProviderId());
        if (provider == null) {
            throw new SfcJsonException("模型提供商不存在");
        }

        Long providerUid = provider.getUid();
        if (providerUid != null && providerUid != SfcUserConstants.PUBLIC_USER_ID && !providerUid.equals(callerId)) {
            throw new SfcJsonException("无权访问该模型提供商");
        }

        LlmChatAdapter adapter = adapterRegistry.getAdapter(provider.getAdapter());
        return new LlmContext(model, provider, adapter);
    }

    /**
     * LLM 调用上下文，封装一轮 CHAT 所需的 model / provider / adapter 三元组。
     */
    public record LlmContext(LlmModel model, LlmProvider provider, LlmChatAdapter adapter) {
    }
}