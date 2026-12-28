package com.sfc.ai.model.media;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 支持返回媒体附件的 AI 工具统一响应模型。
 *
 * <p>普通工具正常返回文本或普通对象；当内建 {@code @Tool} 方法声明返回本类型时，
 * 框架会自动识别并拆包：将 {@link #message} 作为工具文本结果回传给模型并展示给前端，
 * 将 {@link #attachments} 写入工具结果属性（供模型装配媒体）与前端通知载荷。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MediaToolResult {

    /** 返回给模型与前端展示的工具结果说明文本。 */
    private String message;

    /** 本次工具调用产出的媒体附件元数据列表。 */
    private List<MediaAttachmentVo> attachments;

    /**
     * 使用说明文本与附件列表构造媒体工具响应。
     *
     * @param message     结果说明文本
     * @param attachments 媒体附件列表，可为 null
     * @return 媒体工具响应实例
     */
    public static MediaToolResult of(String message, List<MediaAttachmentVo> attachments) {
        List<MediaAttachmentVo> sanitized = attachments == null
                ? List.of()
                : attachments.stream().filter(Objects::nonNull).toList();
        return new MediaToolResult(message, new ArrayList<>(sanitized));
    }

    /**
     * 使用说明文本与可变参数附件构造媒体工具响应。
     *
     * @param message     结果说明文本
     * @param attachments 媒体附件项
     * @return 媒体工具响应实例
     */
    public static MediaToolResult of(String message, MediaAttachmentVo... attachments) {
        if (attachments == null || attachments.length == 0) {
            return new MediaToolResult(message, List.of());
        }
        return of(message, Arrays.asList(attachments));
    }
}
