package com.sfc.ai.constant;

/**
 * 大模型回应的消息类型
 */
public enum LlmMessageType {
    /** 会话开始确认，表示接收了START_SESSION，并响应本次确定的会话id */
    SESSION_ACK,

    /** 工具调用开始 */
    TOOL_CALL_START,

    /** 工具调用结束 */
    TOOL_CALL_END,

    /** 工具调用告知 */
    TOOL_CALL,

    /** 工具调用请求，需要用户回应 */
    TOOL_CALL_REQ,

    /** 思考/回复纯文本消息 */
    TEXT,

    /** 对话标题更新 */
    TITLE_UPDATE,

    /** 本轮 Token 用量实时更新 */
    USAGE_UPDATE,

    /**已停止回应标记 */
    DONE,

    /** 工具注册确认 */
    REGISTER_TOOL_ACK,

    /** 请求用户批准敏感工具调用 */
    PERMISSION_REQUEST,

    /** 授权模式切换确认 */
    MODE_SWITCHED,

    /** 通用系统提示（如单个 MCP 服务连接降级跳过通知，不中断当前对话轮次） */
    SYSTEM_NOTICE,

    /** 错误 */
    ERROR
}
