package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 读取 AI 会话活动上下文中已引用的媒体模态。
 */
@RequiredArgsConstructor
public class MediaConversationSupport {

    /** Spring AI 会话服务。 */
    private final SessionService sessionService;

    /**
     * 获取指定会话活动上下文中的媒体模态集合。
     *
     * @param conversationId AI 会话 ID
     * @return 活动上下文中的媒体模态集合
     */
    public Set<MediaModality> getActiveModalities(String conversationId) {
        if (!SfcStringUtils.hasText(conversationId)) {
            return Set.of();
        }
        EnumSet<MediaModality> result = EnumSet.noneOf(MediaModality.class);
        List<SessionEvent> events = sessionService.getEvents(conversationId, EventFilter.active());
        for (SessionEvent event : events) {
            if (!event.hasMessage()) {
                continue;
            }
            Message message = event.getMessage();
            if (message instanceof UserMessage) {
                addModalities(result, MediaMessageSupport.getUserAttachments(message));
            } else if (message instanceof ToolResponseMessage toolResponseMessage) {
                addModalities(result, MediaMessageSupport.getToolAttachments(toolResponseMessage));
            }
        }
        return result;
    }

    /**
     * 将附件列表中的模态并入集合。
     *
     * @param target      模态集合
     * @param attachments 附件列表
     */
    private void addModalities(Set<MediaModality> target, List<MediaAttachmentVo> attachments) {
        for (MediaAttachmentVo attachment : attachments) {
            Optional<MediaModality> modality = MediaModality.findByValue(attachment.getModality());
            modality.ifPresent(target::add);
        }
    }
}
