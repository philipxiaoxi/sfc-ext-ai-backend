package com.sfc.ai.core.session;

import com.sfc.ai.model.chat.session.AiTokenUsage;

/**
 * 记录一轮 AI 处理中所有 LLM 子请求的 Token 用量累计与最新上下文占用。
 *
 * <p>单轮对话可能因工具调用循环触发多次 LLM 请求：输入、缓存输入和输出 token
 * 按每次子请求累加；上下文占用取最近一次 LLM 子请求的 {@code promptTokens + completionTokens}。
 * 轮次结束后冻结快照，后续迟到的回调不会再改写本轮统计。
 */
public class AiTurnUsageTracker {

    /** 本轮累计输入 token 数（含缓存） */
    private long inputTokens;

    /** 本轮累计缓存命中输入 token 数 */
    private long cachedInputTokens;

    /** 本轮累计输出 token 数 */
    private long outputTokens;

    /** 本轮最近一次 LLM 调用的上下文占用 token 数 */
    private long contextTokens;

    /** 本轮是否至少记录过一次有效用量 */
    private boolean hasUsage;

    /** 当前轮次是否已冻结 */
    private boolean finished;

    /**
     * 重置为新轮次的初始状态。
     */
    public synchronized void reset() {
        inputTokens = 0L;
        cachedInputTokens = 0L;
        outputTokens = 0L;
        contextTokens = 0L;
        hasUsage = false;
        finished = false;
    }

    /**
     * 累加单次 LLM 子请求的用量，并返回本轮截至目前的累计快照。
     *
     * @param callUsage 单次 LLM 调用的用量快照
     * @return 本轮最新累计快照；若本轮已结束或入参无有效用量则返回 null
     */
    public synchronized AiTokenUsage recordCallUsage(AiTokenUsage callUsage) {
        if (finished || callUsage == null || !callUsage.hasUsage()) {
            return null;
        }
        inputTokens += callUsage.inputTokens();
        cachedInputTokens += callUsage.cachedInputTokens();
        outputTokens += callUsage.outputTokens();
        if (callUsage.contextTokens() > 0) {
            contextTokens = callUsage.contextTokens();
        }
        hasUsage = true;
        return new AiTokenUsage(inputTokens, cachedInputTokens, outputTokens, contextTokens);
    }

    /**
     * 冻结当前轮次的用量统计并返回最终快照。
     *
     * <p>重复调用返回同一份冻结结果；若本轮未采集到任何有效用量则返回 null。
     *
     * @return 冻结后的本轮用量快照，或 null
     */
    public synchronized AiTokenUsage finish() {
        finished = true;
        if (!hasUsage) {
            return null;
        }
        return new AiTokenUsage(inputTokens, cachedInputTokens, outputTokens, contextTokens);
    }
}
