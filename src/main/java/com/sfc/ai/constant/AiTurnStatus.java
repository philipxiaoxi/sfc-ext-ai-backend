package com.sfc.ai.constant;

/**
 * 一次用户发送所触发处理轮次的终态。
 *
 * <p>终态同时用于 WebSocket 的 {@code DONE} 报文和会话日志中的轮次结束记录，
 * 历史恢复时不需要根据中文原因文本猜测结果。
 */
public enum AiTurnStatus {

    /** 模型正常完成本轮回答。 */
    COMPLETED,

    /** 用户主动停止生成。 */
    STOPPED,

    /** 模型响应或轮次执行发生失败。 */
    FAILED,

    /** 连接关闭、切换会话等导致本轮未正常结束。 */
    INTERRUPTED
}
