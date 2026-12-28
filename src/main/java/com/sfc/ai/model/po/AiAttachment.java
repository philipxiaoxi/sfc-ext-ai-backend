package com.sfc.ai.model.po;

import com.sfc.ai.constant.MediaAttachmentSource;
import com.sfc.ai.constant.MediaModality;
import com.sfc.cloud.data.model.SfcAuditModel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * AI 对话直接发送给模型的一条附件元数据。
 *
 * <p>附件字节只保存在 core 的 AttachStorage 中；本实体只记录存储定位、所有者、
 * 所属会话及展示所需信息。会话绑定后 {@link #conversationId} 可用于后续按对话清理。</p>
 */
@Getter
@Setter
@Entity
@Table(name = "ai_attachment", indexes = {
        @Index(name = "uk_ai_attachment_key", columnList = "attachmentKey", unique = true),
        @Index(name = "idx_ai_attachment_conversation_id", columnList = "conversationId"),
        @Index(name = "idx_ai_attachment_uid", columnList = "uid")
})
public class AiAttachment extends SfcAuditModel {

    /** 对外及 Session 引用的不透明附件 ID（UUID）。 */
    @Column(nullable = false)
    private String attachmentKey;

    /** 附件所属的 AI 会话 ID；本地上传在首次发送前为空。 */
    private String conversationId;

    /** 媒体模态标识，取值见 {@link MediaModality#getValue()}，当前仅 {@link MediaModality#IMAGE}。 */
    private String modality;

    /** 根据文件内容识别出的 MIME 类型。 */
    private String mimeType;

    /** 原始文件名，仅用于展示。 */
    private String originalName;

    /** 原始文件字节数。 */
    private Long sizeBytes;

    /** AttachStorage 存储域。 */
    private String storageDomain;

    /** AttachStorage 存储域内的相对路径。 */
    private String storagePath;

    /** 附件来源类型。 */
    @Enumerated(EnumType.STRING)
    private MediaAttachmentSource sourceType;
}
