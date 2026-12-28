package com.sfc.ai.core.tool;

import com.sfc.ai.model.media.MediaAttachmentVo;

import java.util.List;
import java.util.Objects;

/**
 * 单次工具调用的结构化执行结果。
 *
 * <p>由 {@link com.sfc.ai.core.ToolExecutionManager} 在工具执行完成后统一拆包产出，
 * 同时供前端 {@code TOOL_CALL_END} 通知与 {@link SfcToolCallingManager} 构造
 * {@code ToolResultPart} 复用，避免重复解析工具返回值。</p>
 *
 * @param text        回传给模型并展示给前端的文本结果，永不为 null
 * @param attachments 本次工具调用产出的媒体附件元数据列表，永不为 null 且不可变
 */
public record ToolCallExecutionResult(String text, List<MediaAttachmentVo> attachments) {

    /**
     * 规范化字段，保证文本与附件列表均非空且过滤掉空附件元素。
     */
    public ToolCallExecutionResult {
        text = text != null ? text : "";
        attachments = attachments == null
                ? List.of()
                : attachments.stream().filter(Objects::nonNull).toList();
    }

    /**
     * 构造不含附件的纯文本执行结果。
     *
     * @param text 工具返回的文本结果
     * @return 执行结果实例
     */
    public static ToolCallExecutionResult textOnly(String text) {
        return new ToolCallExecutionResult(text, List.of());
    }

    /**
     * 构造包含文本与媒体附件的执行结果。
     *
     * @param text        工具结果说明文本
     * @param attachments 媒体附件元数据列表
     * @return 执行结果实例
     */
    public static ToolCallExecutionResult of(String text, List<MediaAttachmentVo> attachments) {
        return new ToolCallExecutionResult(text, attachments);
    }
}
