package com.sfc.ai.controller;

import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.ai.service.AiAttachmentService;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * AI 对话附件接口。
 */
@RestController
@RequestMapping("/api/ai/attachment")
@RequiredArgsConstructor
public class AiAttachmentController {

    /** 附件服务。 */
    private final AiAttachmentService attachmentService;

    /**
     * 上传一张本地图片作为待发送附件，仅登录用户可用。
     *
     * @param file 上传的图片文件
     * @return 附件公开元数据
     */
    @PostMapping("upload")
    public SfcJsonResult<MediaAttachmentVo> upload(@RequestPart("file") MultipartFile file) {
        Long uid = SfcCurrentUserSupport.getCurrentUid();
        if (uid == null) {
            throw new SfcJsonException(401, "请先登录后上传附件");
        }
        return SfcJsonResult.getInstance(attachmentService.uploadImage(file, uid));
    }

    /**
     * 返回附件原始字节，供所属会话历史展示；调用方必须有权读取该会话或附件。
     *
     * @param attachmentId 附件 ID
     * @return 附件内容响应
     */
    @GetMapping("content")
    public ResponseEntity<byte[]> content(@RequestParam("attachmentId") String attachmentId) {
        AiAttachment attachment = attachmentService.requireReadableAttachment(attachmentId);
        byte[] bytes = attachmentService.readBytes(attachment);
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(attachment.getMimeType());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(bytes.length)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                                .filename(attachment.getOriginalName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(bytes);
    }
}
