package com.sfc.ai.model.chat.payload;

import lombok.Data;

/**
 * TOOL_CALL_START 消息类型的专属数据，包含 LLM 发起的工具调用 id、名称和参数。
 */
@Data
public class ToolCallStartPayload {
    /**
     * 工具调用 id，用于关联 TOOL_CALL_START 与 TOOL_CALL_END
     */
    private String id;

    /**
     * 工具名称
     */
    private String name;

    /**
     * 工具参数（JSON 格式，未超出单条消息大小上限时有值）
     */
    private String arguments;

    /**
     * 工具输入参数是否因体积过大而未通过 WebSocket 下发。
     * 为 true 时 {@link #arguments} 会被置空，客户端需按会话 ID 与工具调用 ID 调用详情接口获取完整内容。
     */
    private boolean argumentsTooLarge;
}
