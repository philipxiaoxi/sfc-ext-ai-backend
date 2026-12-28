package com.sfc.ai.model.vo;

import com.sfc.ai.model.media.MediaAttachmentVo;
import lombok.Data;

import java.util.List;

/**
 * 单次工具调用的完整详情 VO（包含输入参数与执行结果）。
 */
@Data
public class ToolCallDetailVo {
    /**
     * 工具调用 ID
     */
    private String toolCallId;

    /**
     * 工具名称
     */
    private String toolName;

    /**
     * 工具输入参数（JSON 格式字符串）
     */
    private String arguments;

    /**
     * 工具执行结果（JSON 序列化字符串，未找到结果时可能为 null）
     */
    private String result;

    /**
     * 本次工具调用直接送入模型的媒体附件元数据
     */
    private List<MediaAttachmentVo> attachments;
}
