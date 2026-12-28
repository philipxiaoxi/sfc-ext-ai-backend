package com.sfc.ai.core.adapter;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * LLM 聊天模型适配器接口。
 * <p>
 * 每种大模型提供商（OpenAI、DeepSeek 等）实现此接口，用于根据 {@link LlmProvider} 和
 * {@link LlmModel} 的配置创建对应的 Spring AI {@link ChatModel} 实例。
 * <p>
 * 实现类需注册为 Spring Bean，将由 {@link LlmChatAdapterRegistry} 自动发现。
 */
public interface LlmChatAdapter {

    /**
     * 获取适配器唯一标识，如 "openai"、"deepseek"
     *
     * @return 适配器 ID
     */
    String getId();

    /**
     * 获取适配器显示名称，如 "OpenAI"、"DeepSeek"
     *
     * @return 显示名称
     */
    String getName();

    /**
     * 获取适配器图标标识。
     * <p>
     * 可以是 Material Design Icon 名称、HTTP/HTTPS 图片 URL 或 base64 图片 Data URL。
     *
     * @return 图标标识，可为 null
     */
    default String getIcon() {
        return "mdi-robot-outline";
    }

    /**
     * 获取适配器的默认配置。
     * <p>
     * 默认返回空配置，适配器可按需提供默认请求地址等配置项。
     *
     * @return 适配器默认配置
     */
    default AdapterDefaultConfig getDefaultConfig() {
        return new AdapterDefaultConfig();
    }

    /**
     * 根据提供商配置和模型配置创建 Spring AI {@link ChatModel} 实例。
     *
     * @param provider 提供商配置（含 API Key、请求地址等）
     * @param model    模型配置（含模型 ID、推理效果等）
     * @return ChatModel 实例
     */
    ChatModel createChatModel(LlmProvider provider, LlmModel model);

    /**
     * 从模型响应中提取推理内容（Chain of Thought）。
     * <p>
     * 各适配器根据自身模型响应的具体类型提取 CoT 内容，供 {@code ChatRunner} 以流式
     * TEXT 消息实时下发给前端展示。会话记忆中的 reasoning 由 Spring AI 原生
     * {@code ReasoningPart} 随 {@code AssistantMessage} 持久化并回放，不依赖本方法。
     * 默认实现返回 null，表示不支持推理内容提取。
     *
     * @param message 模型返回的响应消息
     * @return 推理内容文本，如果不支持或不存在则返回 null
     */
    @Nullable
    default String extractReasoningContent(AssistantMessage message) {
        return message.getReasoning().stream().map(ReasoningPart::text).filter(StringUtils::hasText).collect(Collectors.joining("\n"));
    }

    /**
     * 预处理即将发送给 LLM 的消息列表。
     * <p>
     * 适配器可将通用消息类型转换为提供商特定的消息类型，确保序列化为 HTTP 请求时不丢失。
     * reasoning 已是 Spring AI 消息的标准 {@code ReasoningPart}，由模型实现原生回放。
     * 默认实现直接返回原列表，无需转换的适配器无需重写。
     *
     * @param messages 当前请求的消息列表（含从 Spring AI Session 恢复的历史消息）
     * @return 预处理后的消息列表
     */
    default List<Message> preprocessMessages(List<Message> messages) {
        return messages;
    }

    /**
     * 判断当前适配器是否实际支持向模型发送指定媒体模态。
     *
     * <p>模型配置的 {@code inputModalities} 只表示模型能力声明，后端还需通过本方法确认
     * 适配器能正确序列化对应媒体。默认不支持，具体适配器按实际实现覆盖。</p>
     *
     * @param modality 媒体模态标识，取值见 {@link MediaModality#getValue()}
     * @return 适配器支持该模态时返回 true
     */
    default boolean supportsInputModality(String modality) {
        return false;
    }

    /**
     * 从模型响应的 {@link Usage} 中提取缓存命中的输入 token 数。
     * <p>
     * 默认优先读取 Spring AI 标准的 {@link Usage#getCacheReadInputTokens()}；
     * 若未填充且 {@code nativeUsage} 为通用 {@link Map}，则回退检查常见的
     * {@code prompt_tokens_details.cached_tokens} 与 {@code prompt_cache_hit_tokens} 字段。
     * 各厂商适配器可按自身原生对象类型重写扩展。
     *
     * @param usage Spring AI 用量对象，可为 null
     * @return 缓存命中的输入 token 数，无法确定时返回 null
     */
    @Nullable
    default Long extractCachedInputTokens(@Nullable Usage usage) {
        if (usage == null) {
            return null;
        }
        Long cached = usage.getCacheReadInputTokens();
        if (cached != null) {
            return Math.max(0L, cached);
        }
        Object nativeUsage = usage.getNativeUsage();
        if (nativeUsage instanceof Map<?, ?> map) {
            Object details = map.get("prompt_tokens_details");
            if (details instanceof Map<?, ?> detailsMap) {
                Object cachedVal = detailsMap.get("cached_tokens");
                if (cachedVal instanceof Number num) {
                    return Math.max(0L, num.longValue());
                }
            }
            Object hitVal = map.get("prompt_cache_hit_tokens");
            if (hitVal instanceof Number num) {
                return Math.max(0L, num.longValue());
            }
        }
        return null;
    }
}
