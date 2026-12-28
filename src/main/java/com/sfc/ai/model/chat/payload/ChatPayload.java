package com.sfc.ai.model.chat.payload;

import com.sfc.ai.model.media.MediaAttachmentRef;
import lombok.Data;

import java.util.List;

/**
 * CHAT 消息类型的专属数据。
 */
@Data
public class ChatPayload {
    /**
     * 模型 ID
     */
    private Long modelId;

    /**
     * 聊天内容；允许在附带媒体附件时为空
     */
    private String content;

    /**
     * 本轮显式附带的媒体附件引用（网盘引用或已上传附件 ID）
     */
    private List<MediaAttachmentRef> attachments;
}
