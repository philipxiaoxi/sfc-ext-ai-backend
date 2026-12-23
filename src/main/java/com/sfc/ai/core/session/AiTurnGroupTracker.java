package com.sfc.ai.core.session;

import com.sfc.ai.model.chat.payload.TextPayload;

import java.util.ArrayList;
import java.util.List;

/**
 * 记录一轮 AI 处理中各个连续折叠组的耗时。
 *
 * <p>分组口径与前端一致：有内容的助手正文是分组边界；正文之间连续的思考内容和
 * 工具调用属于同一组。首个可直接看到的思考或工具调用开启分组，正文开始或轮次结束
 * 时结束当前分组并冻结耗时。跟踪器只观察出站消息，不参与消息发送与工具执行。
 */
public class AiTurnGroupTracker {

    /** 当前分组开始计时的时间戳；没有进行中的分组时为负数。 */
    private long activeGroupStartedAt = -1L;

    /** 已结束分组的耗时（毫秒），按发生顺序排列。 */
    private final List<Long> finishedGroupDurations = new ArrayList<>();

    /** 当前轮次是否已经结束；结束后忽略清理阶段可能迟到的出站事件。 */
    private boolean finished;

    /**
     * 重置为新轮次的初始状态。
     *
     * <p>保持跟踪器实例不变，使同连接的聊天执行器和工具执行器可以复用同一引用。
     */
    public synchronized void reset() {
        activeGroupStartedAt = -1L;
        finishedGroupDurations.clear();
        finished = false;
    }

    /**
     * 观察一条下发给客户端的 TEXT 载荷。
     *
     * <p>同一载荷可能同时携带思考与正文，按前端消费顺序先处理思考再处理正文：
     * 思考开启或延续折叠组，正文结束当前折叠组。
     *
     * @param payload 要发送的文本载荷
     * @param now     观察到该载荷的毫秒时间戳
     */
    public synchronized void onTextPayload(TextPayload payload, long now) {
        if (finished || payload == null) {
            return;
        }
        String reasoning = payload.getReasoningContent();
        if (reasoning != null && !reasoning.isEmpty()) {
            onFoldableContent(now);
        }
        String content = payload.getContent();
        if (content != null && !content.isEmpty()) {
            onAssistantText(now);
        }
    }

    /**
     * 观察一次工具调用开始事件。
     *
     * <p>连续的工具调用与紧邻的思考共用当前分组；正文之后的首个工具调用开启新组。
     *
     * @param now 观察到工具开始事件的毫秒时间戳
     */
    public synchronized void onToolCallStart(long now) {
        if (finished) {
            return;
        }
        onFoldableContent(now);
    }

    /**
     * 结束当前轮次的统计并返回各折叠组耗时快照。
     *
     * <p>对尚未遇到正文的最后一组，以轮次结束时间作为其终止时间。重复调用返回同一份
     * 已冻结的耗时列表。
     *
     * @param now 本轮结束的毫秒时间戳
     * @return 按发生顺序排列的各折叠组耗时（毫秒）
     */
    public synchronized List<Long> finish(long now) {
        if (!finished) {
            closeActiveGroup(now);
            finished = true;
        }
        return List.copyOf(finishedGroupDurations);
    }

    /**
     * 记录思考或工具调用，必要时开启新的折叠组。
     *
     * @param now 当前毫秒时间戳
     */
    private void onFoldableContent(long now) {
        if (activeGroupStartedAt < 0) {
            activeGroupStartedAt = now;
        }
    }

    /**
     * 遇到助手正文时结束当前折叠组；连续正文片段不会产生空分组。
     *
     * @param now 当前毫秒时间戳
     */
    private void onAssistantText(long now) {
        closeActiveGroup(now);
    }

    /**
     * 关闭当前正在计时的折叠组并记录耗时。
     *
     * @param now 当前毫秒时间戳
     */
    private void closeActiveGroup(long now) {
        if (activeGroupStartedAt < 0) {
            return;
        }
        finishedGroupDurations.add(Math.max(0, now - activeGroupStartedAt));
        activeGroupStartedAt = -1L;
    }
}
