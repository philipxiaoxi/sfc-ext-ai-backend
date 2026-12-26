package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.ai.service.AiAttachmentService;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 在模型调用前按 Session 中的附件引用从 AttachStorage 装配媒体。
 *
 * <p>装配结果只用于本次模型调用，不写回 Session；因此 Session 中始终只保留附件引用元数据。
 * 工具读取的媒体也会在此转换为紧随工具结果之后的用户侧媒体消息，避免依赖供应商对工具结果媒体的支持。</p>
 */
@RequiredArgsConstructor
public class MediaMessageHydrator {

    /** 无正文且仅有媒体时，提供给模型的默认指令。 */
    private static final String MEDIA_ONLY_TEXT = "请查看随消息提供的媒体内容。";

    /** 附件服务。 */
    private final AiAttachmentService attachmentService;

    /**
     * 为一批模型调用消息装配媒体内容。
     *
     * @param messages 模型调用前的消息列表（包含从 Session 恢复的历史）
     * @param cache    一次模型调用周期内的附件媒体缓存
     * @return 已完成媒体装配的消息列表
     */
    public List<Message> hydrate(List<Message> messages, Map<String, Media> cache) {
        List<Message> result = new ArrayList<>(messages.size() + 2);
        for (Message message : messages) {
            if (message instanceof UserMessage userMessage) {
                result.add(hydrateUserMessage(userMessage, cache));
            } else if (message instanceof ToolResponseMessage toolMessage) {
                List<MediaAttachmentVo> attachments = MediaMessageSupport.getToolAttachments(toolMessage);
                if (attachments.isEmpty()) {
                    result.add(toolMessage);
                } else {
                    result.add(ToolResponseMessage.builder().responses(toolMessage.getResponses()).build());
                    result.add(buildToolMediaMessage(attachments, cache));
                }
            } else {
                result.add(message);
            }
        }
        return result;
    }

    /**
     * 将用户消息中的附件引用装配为 Spring AI Media。
     *
     * @param userMessage 原始用户消息
     * @param cache       媒体缓存
     * @return 带媒体的用户消息；没有附件时返回原消息
     */
    private UserMessage hydrateUserMessage(UserMessage userMessage, Map<String, Media> cache) {
        List<MediaAttachmentVo> attachments = MediaMessageSupport.getUserAttachments(userMessage);
        if (attachments.isEmpty()) {
            return userMessage;
        }
        List<Media> allMedia = new ArrayList<>(userMessage.getMedia());
        allMedia.addAll(loadMedia(attachments, cache));
        UserMessage.Builder builder = userMessage.mutate().media(allMedia);
        if (!SfcStringUtils.hasText(userMessage.getText())) {
            builder.text(MEDIA_ONLY_TEXT);
        }
        return builder.build();
    }

    /**
     * 为工具读取的媒体构造模型可见的用户侧消息。
     *
     * @param attachments 工具结果携带的附件
     * @param cache       媒体缓存
     * @return 带媒体内容的消息
     */
    private UserMessage buildToolMediaMessage(List<MediaAttachmentVo> attachments, Map<String, Media> cache) {
        StringBuilder text = new StringBuilder("以下媒体文件由工具读取并提供给你查看：");
        for (MediaAttachmentVo attachment : attachments) {
            text.append("\n- ").append(attachment.getName());
        }
        return UserMessage.builder()
                .text(text.toString())
                .media(loadMedia(attachments, cache))
                .build();
    }

    /**
     * 按附件元数据从 AttachStorage 加载媒体。
     *
     * @param attachments 附件元数据列表
     * @param cache       本次模型调用周期内的媒体缓存
     * @return Spring AI 媒体列表
     */
    private List<Media> loadMedia(List<MediaAttachmentVo> attachments, Map<String, Media> cache) {
        List<Media> result = new ArrayList<>(attachments.size());
        for (MediaAttachmentVo attachment : attachments) {
            String key = attachment.getAttachmentId();
            Media cached = cache.get(key);
            if (cached != null) {
                result.add(cached);
                continue;
            }
            AiAttachment entity = attachmentService.requireAttachment(key);
            byte[] bytes = attachmentService.readBytes(entity);
            if (bytes.length == 0) {
                throw new SfcJsonException(422, "附件内容为空，无法送入模型: " + attachment.getName());
            }
            // 未知模态（例如未来版本写入的会话）不允许被当前版本静默降级发送。
            MediaModality.fromValue(attachment.getModality());
            Media media = Media.builder()
                    .mimeType(MimeType.valueOf(attachment.getMimeType()))
                    .data(bytes)
                    .name(attachment.getName())
                    .build();
            cache.put(key, media);
            result.add(media);
        }
        return result;
    }
}
