package com.sfc.ai.core.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.http.HttpHeaders;

import java.util.Optional;
import java.util.stream.Collectors;

/**
 * DeepSeek 适配器，使用 Spring AI 的 {@link DeepSeekChatModel} 创建聊天模型实例。
 */
public class DeepSeekChatAdapter implements LlmChatAdapter {

    @Override
    public String getId() {
        return "deepseek";
    }

    @Override
    public String getName() {
        return "DeepSeek";
    }

    @Override
    public AdapterDefaultConfig getDefaultConfig() {
        return new AdapterDefaultConfig("https://api.deepseek.com");
    }

    @Override
    public ChatModel createChatModel(LlmProvider provider, LlmModel model) {
        DeepSeekApi deepSeekApi = DeepSeekApi.builder()
                .apiKey(provider.getApiKey())
                .baseUrl(provider.getBaseUrl())
                .headers(
                        Optional.ofNullable(provider.getCustomHeader())
                                .filter(SfcStringUtils::hasText)
                                .map(h -> {
                                    HttpHeaders httpHeaders = new HttpHeaders();
                                    try {
                                        SfcMapperHolder.parseJsonToMap(h, String.class, String.class).forEach(httpHeaders::add);
                                    } catch (JsonProcessingException e) {
                                        throw new RuntimeException(e);
                                    }
                                    return httpHeaders;
                                })
                                .orElseGet(HttpHeaders::new)
                )
                .build();

        DeepSeekChatOptions options = DeepSeekChatOptions.builder()
                .model(model.getModelId())
                .build();

        return DeepSeekChatModel.builder()
                .deepSeekApi(deepSeekApi)
                .options(options)
                .build();
    }

    @Nullable
    @Override
    public String extractReasoningContent(AssistantMessage message) {
        return message.getReasoning().stream().map(ReasoningPart::text).collect(Collectors.joining("\n"));
    }

    @Nullable
    @Override
    public Long extractCachedInputTokens(@Nullable Usage usage) {
        Long standard = LlmChatAdapter.super.extractCachedInputTokens(usage);
        if (standard != null) {
            return standard;
        }
        if (usage != null && usage.getNativeUsage() instanceof DeepSeekApi.Usage dsUsage) {
            DeepSeekApi.Usage.PromptTokensDetails details = dsUsage.promptTokensDetails();
            if (details != null) {
                return Math.max(0L, details.cachedTokens().longValue());
            }
        }
        return null;
    }

}
