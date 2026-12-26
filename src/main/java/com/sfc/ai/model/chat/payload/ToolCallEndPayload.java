package com.sfc.ai.model.chat.payload;

import com.sfc.ai.model.media.MediaAttachmentVo;
import lombok.Data;

import java.util.List;

/**
 * TOOL_CALL_END 消息类型的专属数据，包含工具调用 id、名称、执行结果和状态。
 */
@Data
public class ToolCallEndPayload {
    /**
     * 工具调用 id，用于关联 TOOL_CALL_START 与 TOOL_CALL_END
     */
    private String id;

    /**
     * 工具名称
     */
    private String name;

    /**
     * 工具执行结果（{@link ToolCallStatus#SUCCESS} 且未超出单条消息大小上限时有值）
     */
    private String result;

    /**
     * 工具执行结果是否因体积过大而未通过 WebSocket 下发。
     * 为 true 时 {@link #result} 会被置空，客户端需按会话 ID 与工具调用 ID 调用查询接口获取完整结果。
     */
    private boolean resultTooLarge;

    /**
     * 工具调用执行状态：SUCCESS / ERROR / CANCELLED
     */
    private ToolCallStatus status;

    /**
     * 错误信息（{@link ToolCallStatus#ERROR} 或 {@link ToolCallStatus#CANCELLED} 时有值）
     */
    private String errorMessage;

    /**
     * 本次工具调用读取并加入会话上下文的媒体附件元数据（当前仅 read_netdisk_image 图片）
     */
    private List<MediaAttachmentVo> attachments;
}
