package com.sfc.ai.model.chat.session;

import com.sfc.ai.model.chat.payload.UsageUpdatePayload;

/**
 * Token 用量统计快照。
 *
 * <p>统一承载单次 LLM 调用、单轮累计或整个会话累计的 token 消耗，以及最近一次 LLM
 * 调用结束后的上下文占用规模。
 *
 * @param inputTokens       输入 token 总数（包含缓存命中部分）
 * @param cachedInputTokens 缓存命中的输入 token 数（不超过 {@code inputTokens}）
 * @param outputTokens      输出 token 数
 * @param contextTokens     最近一次 LLM 调用的上下文占用 token 数（{@code promptTokens + completionTokens}）
 */
public record AiTokenUsage(
        long inputTokens,
        long cachedInputTokens,
        long outputTokens,
        long contextTokens
) {

    /**
     * 规范化各计数字段，避免异常响应出现负数或缓存命中数超过总输入数。
     */
    public AiTokenUsage {
        inputTokens = Math.max(0L, inputTokens);
        cachedInputTokens = Math.min(inputTokens, Math.max(0L, cachedInputTokens));
        outputTokens = Math.max(0L, outputTokens);
        contextTokens = Math.max(0L, contextTokens);
    }

    /**
     * 判断当前快照是否包含任何有效用量数据。
     *
     * @return 任一计数字段大于 0 时返回 true
     */
    public boolean hasUsage() {
        return inputTokens > 0 || cachedInputTokens > 0 || outputTokens > 0 || contextTokens > 0;
    }

    /**
     * 计算总消耗 token 数（输入 + 输出）。
     *
     * @return 总 token 数
     */
    public long totalTokens() {
        return inputTokens + outputTokens;
    }

    /**
     * 累加另一份用量快照：输入/缓存输入/输出求和，上下文占用取较新快照中的有效值。
     *
     * @param next 后续发生的用量快照，可为 null
     * @return 合并后的新快照
     */
    public AiTokenUsage accumulate(AiTokenUsage next) {
        if (next == null || !next.hasUsage()) {
            return this;
        }
        long nextContext = next.contextTokens > 0 ? next.contextTokens : this.contextTokens;
        return new AiTokenUsage(
                this.inputTokens + next.inputTokens,
                this.cachedInputTokens + next.cachedInputTokens,
                this.outputTokens + next.outputTokens,
                nextContext
        );
    }

    /**
     * 转换为协议与接口传输用的 {@link UsageUpdatePayload}。
     *
     * @return 用量传输对象
     */
    public UsageUpdatePayload toPayload() {
        return new UsageUpdatePayload(inputTokens, cachedInputTokens, outputTokens, contextTokens);
    }
}
