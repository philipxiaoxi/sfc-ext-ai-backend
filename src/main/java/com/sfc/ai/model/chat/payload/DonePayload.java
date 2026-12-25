package com.sfc.ai.model.chat.payload;

import com.sfc.ai.constant.AiTurnStatus;
import lombok.Data;

import java.util.List;

/**
 * DONE 消息类型的专属数据。
 */
@Data
public class DonePayload {
    /**
     * 停止原因
     */
    private String reason;

    /**
     * 模型表示
     */
    private String modelId;

    /**
     * 调用耗时（毫秒）
     */
    private Long time;

    /**
     * 本轮最终状态；旧客户端可忽略该字段，仍按原因展示。
     */
    private AiTurnStatus status;

    /**
     * 本轮各连续思考/工具折叠组的耗时（毫秒），按发生顺序排列。
     */
    private List<Long> groupDurations;

    /**
     * 本轮冻结的 Token 用量与最新上下文快照；未采集到用量时为 null。
     */
    private UsageUpdatePayload usage;
}
