package com.sfc.ai.model.media;

import lombok.Data;

/**
 * CHAT 请求中引用的一条媒体附件。
 *
 * <p>同一结构同时承载网盘引用与本地上传附件引用；具体必填字段由来源决定。</p>
 */
@Data
public class MediaAttachmentRef {

    /** 媒体模态标识，当前仅支持 image。 */
    private String modality;

    /** 来源：netdisk 表示网盘引用，attachment 表示已上传的附件 ID。 */
    private String source;

    /** 已上传附件 ID（source=attachment 时必填）。 */
    private String attachmentId;

    /** 网盘类型 public/private（source=netdisk 时必填）。 */
    private String disk;

    /** 网盘文件所在目录（source=netdisk 时必填）。 */
    private String path;

    /** 网盘文件名（source=netdisk 时必填）。 */
    private String name;
}
