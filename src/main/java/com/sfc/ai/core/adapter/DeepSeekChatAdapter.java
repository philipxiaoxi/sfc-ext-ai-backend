package com.sfc.ai.core.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.openai.core.JsonNumber;
import com.openai.core.JsonValue;
import com.openai.models.completions.CompletionUsage;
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
 * DeepSeek 适配器。
 *
 * <p>DeepSeek 原生客户端只支持字符串正文，不能发送图片。本适配器统一使用 Spring AI 的
 * OpenAI 兼容客户端访问 DeepSeek 的 Chat Completions 接口；该客户端已处理
 * {@code reasoning_content} 回放、流式工具调用和用量统计，并可发送多模态内容部件。</p>
 */
public class DeepSeekChatAdapter extends OpenAiChatAdapter implements LlmChatAdapter {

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
    public boolean supportsInputModality(String modality) {
        return "image".equalsIgnoreCase(modality);
    }

}
