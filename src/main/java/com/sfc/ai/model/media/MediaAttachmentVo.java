package com.sfc.ai.model.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.po.AiAttachment;
import lombok.Data;

/**
 * 对前端公开的附件元数据；不包含附件字节。
 */
@Data
public class MediaAttachmentVo {

    /** 附件 ID，用于在所属会话内读取附件内容。 */
    private String attachmentId;

    /** 媒体模态标识，取值见 {@link MediaModality#getValue()}。 */
    private String modality;

    /** 服务端根据文件内容识别出的 MIME 类型。 */
    private String mimeType;

    /** 原始文件名。 */
    private String name;

    /** 原始文件字节数。 */
    private Long size;

    /**
     * 从附件实体转换公开元数据。
     *
     * @param attachment 附件实体
     * @return 公开附件元数据
     */
    public static MediaAttachmentVo from(AiAttachment attachment) {
        MediaAttachmentVo vo = new MediaAttachmentVo();
        vo.setAttachmentId(attachment.getAttachmentKey());
        vo.setModality(attachment.getModality());
        vo.setMimeType(attachment.getMimeType());
        vo.setName(attachment.getOriginalName());
        vo.setSize(attachment.getSizeBytes());
        return vo;
    }
}
