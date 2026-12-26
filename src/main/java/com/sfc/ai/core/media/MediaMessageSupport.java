package com.sfc.ai.core.media;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcMapperHolder;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 媒体附件在 Spring AI Session 消息中的元数据编解码工具。
 *
 * <p>Session 只保存附件引用元数据，不保存媒体字节；模型调用前的媒体装配由
 * {@link MediaMessageHydrator} 完成。</p>
 */
public final class MediaMessageSupport {

    /** UserMessage metadata 中保存附件 JSON 数组的键。 */
    public static final String USER_ATTACHMENTS_METADATA_KEY = "sfc.ai.attachments";

    /** ToolResultPart attributes 中保存附件 JSON 数组的键。 */
    public static final String TOOL_ATTACHMENTS_ATTRIBUTE_KEY = "sfc.ai.attachments";

    private static final TypeReference<List<MediaAttachmentVo>> ATTACHMENT_LIST_TYPE =
            new TypeReference<>() {
            };

    private MediaMessageSupport() {
    }

    /**
     * 构造只包含正文与附件引用的用户消息；媒体字节在模型调用前按引用装配。
     *
     * @param text        用户正文
     * @param attachments 附件元数据列表
     * @return 可写入 Session 的用户消息
     */
    public static UserMessage buildUserMessage(String text, List<MediaAttachmentVo> attachments) {
        String safeText = text == null ? "" : text;
        if (attachments == null || attachments.isEmpty()) {
            return UserMessage.builder().text(safeText).build();
        }
        return UserMessage.builder()
                .text(safeText)
                .metadata(Map.of(USER_ATTACHMENTS_METADATA_KEY, encode(attachments)))
                .build();
    }

    /**
     * 读取用户消息 metadata 中的附件列表。
     *
     * @param message 消息
     * @return 附件列表；不存在时为不可变空列表
     */
    public static List<MediaAttachmentVo> getUserAttachments(Message message) {
        if (!(message instanceof UserMessage)) {
            return List.of();
        }
        Object value = message.getMetadata().get(USER_ATTACHMENTS_METADATA_KEY);
        if (value == null) {
            return List.of();
        }
        return decode(String.valueOf(value));
    }

    /**
     * 读取工具结果属性中的附件列表。
     *
     * @param part 工具结果 part
     * @return 附件列表；不存在时为空列表
     */
    public static List<MediaAttachmentVo> getToolAttachments(ToolResultPart part) {
        if (part == null) {
            return List.of();
        }
        String value = part.attributes().get(TOOL_ATTACHMENTS_ATTRIBUTE_KEY);
        return value == null ? List.of() : decode(value);
    }

    /**
     * 从工具响应消息中提取附件列表。
     *
     * @param message Spring AI 工具响应消息
     * @return 工具结果携带的全部附件
     */
    public static List<MediaAttachmentVo> getToolAttachments(ToolResponseMessage message) {
        if (message == null) {
            return List.of();
        }
        List<MediaAttachmentVo> result = new ArrayList<>();
        for (ToolResultPart part : message.getResults()) {
            result.addAll(getToolAttachments(part));
        }
        return result;
    }

    /**
     * 构造工具结果 part 的附件属性。
     *
     * @param attachments 附件列表
     * @return 可写入 ToolResultPart 的字符串属性
     */
    public static Map<String, String> toToolAttributes(List<MediaAttachmentVo> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return Map.of();
        }
        return Map.of(TOOL_ATTACHMENTS_ATTRIBUTE_KEY, encode(attachments));
    }

    /**
     * 从 read_netdisk_image 工具返回的 JSON 文本中提取附件元数据。
     *
     * @param result 工具结果字符串
     * @return 其中的附件列表；不是图片工具结果或解析失败时为空
     */
    public static List<MediaAttachmentVo> extractAttachmentsFromToolResult(String result) {
        if (result == null || result.isBlank()) {
            return List.of();
        }
        try {
            var root = SfcMapperHolder.mapper.readTree(result);
            if (root == null || !root.isObject() || !root.has("attachments") || !root.get("attachments").isArray()) {
                return List.of();
            }
            List<MediaAttachmentVo> attachments = SfcMapperHolder.mapper.convertValue(
                    root.get("attachments"), ATTACHMENT_LIST_TYPE);
            return attachments == null ? List.of() : attachments;
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 将附件列表编码为 JSON。
     *
     * @param attachments 附件列表
     * @return JSON 字符串
     */
    public static String encode(List<MediaAttachmentVo> attachments) {
        try {
            return SfcMapperHolder.mapper.writeValueAsString(attachments);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化媒体附件元数据失败", e);
        }
    }

    /**
     * 将 JSON 解码为附件列表。
     *
     * @param json 附件 JSON
     * @return 附件列表
     */
    public static List<MediaAttachmentVo> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<MediaAttachmentVo> result = SfcMapperHolder.mapper.readValue(json, ATTACHMENT_LIST_TYPE);
            return result == null ? List.of() : Collections.unmodifiableList(result);
        } catch (JsonProcessingException e) {
            throw new SfcJsonException(500, "解析会话附件元数据失败: " + e.getMessage());
        }
    }

}
