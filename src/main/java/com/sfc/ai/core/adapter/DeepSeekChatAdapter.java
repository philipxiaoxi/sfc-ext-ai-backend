package com.sfc.ai.core.adapter;

import com.sfc.ai.constant.MediaModality;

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
        return MediaModality.IMAGE.getValue().equalsIgnoreCase(modality);
    }

}
