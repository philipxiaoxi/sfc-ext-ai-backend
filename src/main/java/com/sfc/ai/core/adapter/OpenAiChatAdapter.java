package com.sfc.ai.core.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.openai.core.JsonNumber;
import com.openai.core.JsonValue;
import com.openai.models.completions.CompletionUsage;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * OpenAI 适配器，使用 Spring AI 的 {@link OpenAiChatModel} 创建聊天模型实例。
 */
public class OpenAiChatAdapter implements LlmChatAdapter {

    @Override
    public String getId() {
        return "openai";
    }

    @Override
    public String getName() {
        return "OpenAI";
    }

    @Override
    public AdapterDefaultConfig getDefaultConfig() {
        return new AdapterDefaultConfig("https://api.openai.com/v1");
    }

    @Override
    public ChatModel createChatModel(LlmProvider provider, LlmModel model) {
        return OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                        .model(model.getModelId())
                        .customHeaders(
                                Optional.ofNullable(provider.getCustomHeader())
                                        .filter(SfcStringUtils::hasText)
                                        .map(h -> {
                                            try {
                                                return SfcMapperHolder.mapper.readValue(h, new TypeReference<Map<String, String>>(){});
                                            } catch (JsonProcessingException e) {
                                                throw new RuntimeException(e);
                                            }
                                        })
                                        .orElse(Collections.emptyMap())
                        )
                        .apiKey(provider.getApiKey())
                        .baseUrl(provider.getBaseUrl())
                        .reasoningEffort(model.getReasoningEffect())
                        .streamOptions(OpenAiChatOptions.StreamOptions.builder()
                                .includeUsage(true)
                                .build())
                        .build())
                .build();
    }

    /**
     * OpenAI 兼容客户端支持以 image_url 内容部件发送图片。
     *
     * @param modality 媒体模态标识
     * @return 图片模态返回 true，其余暂不支持
     */
    @Override
    public boolean supportsInputModality(String modality) {
        return MediaModality.IMAGE.getValue().equalsIgnoreCase(modality) || MediaModality.TEXT.getValue().equalsIgnoreCase(modality);
    }

    @Nullable
    @Override
    public Long extractCachedInputTokens(@Nullable Usage usage) {
        Long standard = LlmChatAdapter.super.extractCachedInputTokens(usage);
        if (standard != null) {
            return standard;
        }
        if (usage != null && usage.getNativeUsage() instanceof CompletionUsage completionUsage) {
            Optional<Long> cached = completionUsage.promptTokensDetails()
                    .flatMap(CompletionUsage.PromptTokensDetails::cachedTokens);
            if (cached.isPresent()) {
                return Math.max(0L, cached.get());
            }
            // 兼容部分 OpenAI 兼容网关（如 DeepSeek 风格）将缓存命中放在顶层扩展字段 prompt_cache_hit_tokens
            JsonValue hitTokens = completionUsage._allProperties().get("prompt_cache_hit_tokens");
            if (hitTokens instanceof JsonNumber jsonNumber) {
                return Math.max(0L, jsonNumber.value().longValue());
            }
        }
        return null;
    }
}
