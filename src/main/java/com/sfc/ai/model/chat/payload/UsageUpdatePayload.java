package com.sfc.ai.model.chat.payload;

import com.sfc.ai.model.chat.session.AiTokenUsage;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Token 用量统计载荷。
 *
 * <p>同时用于 WebSocket 实时推送（{@code USAGE_UPDATE}）、轮次终态（{@code DONE}）
 * 以及历史会话接口中的轮次与会话汇总返回。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UsageUpdatePayload {

    /** 输入 token 总数（包含缓存命中部分） */
    private Long inputTokens;

    /** 缓存命中的输入 token 数 */
    private Long cachedInputTokens;

    /** 输出 token 数 */
    private Long outputTokens;

    /** 最近一次 LLM 调用的上下文占用 token 数（promptTokens + completionTokens） */
    private Long contextTokens;

    /**
     * 从 {@link AiTokenUsage} 构建协议载荷；无有效用量时返回 null。
     *
     * @param usage 用量统计快照
     * @return 对应的载荷对象，为空或无有效用量时返回 null
     */
    public static UsageUpdatePayload from(AiTokenUsage usage) {
        if (usage == null || !usage.hasUsage()) {
            return null;
        }
        return usage.toPayload();
    }
}
