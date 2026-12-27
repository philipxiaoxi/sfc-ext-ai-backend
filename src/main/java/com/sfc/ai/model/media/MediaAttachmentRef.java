package com.sfc.ai.model.media;

import com.sfc.ai.constant.MediaAttachmentSource;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.constant.NetdiskType;
import lombok.Data;

/**
 * CHAT 请求中引用的一条媒体附件。
 *
 * <p>同一结构同时承载网盘引用与本地上传附件引用；具体必填字段由来源决定。</p>
 */
@Data
public class MediaAttachmentRef {

    /**
     * 媒体模态标识，取值见 {@link MediaModality#getValue()}，当前仅支持
     * {@link MediaModality#IMAGE}（{@code image}）。
     */
    private String modality;

    /**
     * 附件来源，取值见 {@link MediaAttachmentSource#getValue()}：
     * {@link MediaAttachmentSource#NETDISK} 表示网盘引用，
     * {@link MediaAttachmentSource#UPLOAD} 表示已上传的附件 ID。
     */
    private String source;

    /** 已上传附件 ID（{@link MediaAttachmentSource#UPLOAD} 时必填）。 */
    private String attachmentId;

    /**
     * 网盘类型，取值见 {@link NetdiskType#getValue()}：
     * {@link NetdiskType#PUBLIC} 表示公共网盘，
     * {@link NetdiskType#PRIVATE} 表示当前用户的私人网盘
     * （{@link MediaAttachmentSource#NETDISK} 时必填）。
     */
    private String disk;

    /** 网盘文件所在目录（{@link MediaAttachmentSource#NETDISK} 时必填）。 */
    private String path;

    /** 网盘文件名（{@link MediaAttachmentSource#NETDISK} 时必填）。 */
    private String name;
}
