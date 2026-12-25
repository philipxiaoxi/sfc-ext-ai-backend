package com.sfc.ai.model.chat.session;

import com.sfc.ai.constant.AiTurnStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 一轮 AI 处理结束时冻结的结果快照。
 *
 * <p>同一快照同时用于持久化历史终态和拼装下发客户端的 {@code DONE} 报文，
 * 避免实时显示与重新打开历史时得到不同的耗时、状态或 Token 用量。
 *
 * @param status         本轮最终状态
 * @param durationMs     从开始计时到本轮结束的耗时（毫秒）
 * @param modelId        本轮使用的模型标识，未知时可能为空
 * @param reason         面向用户展示的结束原因
 * @param groupDurations 本轮各连续思考/工具折叠组的耗时（毫秒），按发生顺序排列
 * @param usage          本轮冻结的 Token 用量与末次上下文快照，未采集到时为 null
 */
public record AiTurnTerminal(AiTurnStatus status, long durationMs, String modelId, String reason,
                             List<Long> groupDurations, AiTokenUsage usage) {

    /**
     * 规范化总耗时、各分组耗时与 Token 用量，避免异常时钟产生负数或无效空快照。
     */
    public AiTurnTerminal {
        durationMs = Math.max(0, durationMs);
        List<Long> normalizedDurations = new ArrayList<>();
        if (groupDurations != null) {
            for (Long groupDuration : groupDurations) {
                normalizedDurations.add(groupDuration == null ? 0L : Math.max(0L, groupDuration));
            }
        }
        groupDurations = List.copyOf(normalizedDurations);
        usage = (usage != null && usage.hasUsage()) ? usage : null;
    }
}
