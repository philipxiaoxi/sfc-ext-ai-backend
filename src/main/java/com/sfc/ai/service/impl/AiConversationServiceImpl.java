package com.sfc.ai.service.impl;

import com.sfc.ai.model.chat.payload.UsageUpdatePayload;
import com.sfc.ai.model.chat.session.AiTokenUsage;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.core.media.MediaConversationSupport;
import com.sfc.ai.core.media.MediaMessageSupport;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiConversation;
import com.sfc.ai.model.vo.ConversationHistoryVo;
import com.sfc.ai.model.vo.HistoryMessageVo;
import com.sfc.ai.model.vo.ToolCallDetailVo;
import com.sfc.ai.repo.AiConversationRepo;
import com.sfc.ai.service.AiConversationService;
import com.sfc.ai.core.session.AiTurnRecordService;
import com.sfc.cloud.data.service.SfcCrudServiceImpl;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AI 对话记录服务实现。
 * <p>
 * 会话目录（标题、uid、updateAt）由 {@link AiConversation} 维护；消息记忆通过
 * {@link SessionService} 读取 Spring AI Session 事件日志重建，不再使用旧 JPA 记忆链路。
 */
public class AiConversationServiceImpl extends SfcCrudServiceImpl<AiConversation, AiConversationRepo> implements AiConversationService {

    /** Spring AI 会话服务，用于读取事件日志并重建历史消息。 */
    @Autowired
    private SessionService sessionService;

    /** 会话目录 JPA 仓库。 */
    @Autowired
    private AiConversationRepo aiConversationRepo;

    /** 活动上下文媒体模态读取组件。 */
    @Autowired
    private MediaConversationSupport mediaConversationSupport;

    @Override
    public List<AiConversation> findByUidOrderByUpdateAtDesc(Long uid) {
        return repository.findByUidOrderByUpdateAtDesc(uid);
    }

    @Override
    public AiConversation findByConversationId(String conversationId) {
        return aiConversationRepo.findByConversationId(conversationId).orElse(null);
    }

    @Override
    public AiConversation ensureConversation(String conversationId, Long uid) {
        AiConversation existing = findByConversationId(conversationId);
        if (existing != null) {
            return existing;
        }
        AiConversation conversation = new AiConversation();
        conversation.setConversationId(conversationId);
        conversation.setTitle(DEFAULT_TITLE);
        conversation.setUid(uid);
        // 显式写入 updateAt，避免列表按 updateAt DESC 排序时出现 null
        conversation.setUpdateAt(new Date());
        try {
            return aiConversationRepo.saveAndFlush(conversation);
        } catch (DataIntegrityViolationException e) {
            // 并发创建同一会话：唯一索引冲突后回读已提交的记录
            AiConversation concurrent = findByConversationId(conversationId);
            if (concurrent != null) {
                return concurrent;
            }
            throw e;
        }
    }

    @Override
    public boolean updateTitle(String conversationId, String title) {
        return aiConversationRepo.updateTitleByConversationId(conversationId, title) > 0;
    }

    @Override
    public void updateUpdateAt(String conversationId) {
        aiConversationRepo.updateUpdateAtByConversationId(conversationId, new Date());
    }

    @Override
    public ConversationHistoryVo getConversationMessages(String conversationId) {
        AiConversation conversation = aiConversationRepo.findByConversationId(conversationId)
                .orElseThrow(() -> new SfcJsonException("会话不存在"));

        // 读取全量原始消息事件与轮次结束记录：排除压缩摘要的 synthetic 事件，不限制为 active view，
        // 这样压缩覆盖的历史消息仍可完整展示，轮次也能恢复终态与耗时。
        List<SessionEvent> events = sessionService.getEvents(conversationId,
                EventFilter.builder()
                        .eventTypes(Set.of(EventType.MESSAGE, AiTurnRecordService.TURN_FINISHED_EVENT))
                        .excludeSynthetic(true)
                        .build());

        ConversationHistoryVo vo = new ConversationHistoryVo();
        vo.setConversationId(conversationId);
        vo.setTitle(conversation.getTitle());
        vo.setMessages(flattenMessages(events));
        vo.setUsage(aggregateConversationUsage(events));
        vo.setActiveModalities(mediaConversationSupport.getActiveModalities(conversationId).stream()
                .map(MediaModality::getValue)
                .toList());
        return vo;
    }

    @Override
    public ToolCallDetailVo getToolCallDetail(String conversationId, String toolCallId) {
        if (!SfcStringUtils.hasText(conversationId) || !SfcStringUtils.hasText(toolCallId)) {
            throw new SfcJsonException("会话 ID 与工具调用 ID 不能为空");
        }
        List<SessionEvent> events = sessionService.getEvents(conversationId,
                EventFilter.builder()
                        .eventTypes(Set.of(EventType.MESSAGE))
                        .excludeSynthetic(true)
                        .build());

        ToolCallDetailVo detail = new ToolCallDetailVo();
        detail.setToolCallId(toolCallId);
        boolean found = false;

        // 遍历原始消息事件，分别从 ASSISTANT ToolCall 收集参数、从 TOOL Response 收集结果
        for (SessionEvent event : events) {
            if (!event.hasMessage()) {
                continue;
            }
            Message message = event.getMessage();
            if (message instanceof AssistantMessage assistantMessage) {
                for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
                    if (Objects.equals(toolCallId, toolCall.id())) {
                        detail.setToolName(toolCall.name());
                        detail.setArguments(toolCall.arguments());
                        found = true;
                    }
                }
            } else if (message instanceof ToolResponseMessage toolResponseMessage) {
                for (ToolResultPart part : toolResponseMessage.getResults()) {
                    ToolResponseMessage.ToolResponse response = part.toToolResponse();
                    if (Objects.equals(toolCallId, response.id())) {
                        if (!SfcStringUtils.hasText(detail.getToolName())) {
                            detail.setToolName(response.name());
                        }
                        detail.setResult(toJson(response.responseData()));
                        detail.setAttachments(MediaMessageSupport.getToolAttachments(part));
                        found = true;
                    }
                }
            }
        }
        if (!found) {
            throw new SfcJsonException("未找到对应的工具调用记录，可能尚未保存完成，请稍后重试");
        }
        return detail;
    }

    /**
     * 聚合会话历史事件中所有轮次的 Token 用量，并取最后一次有效上下文占用快照。
     *
     * @param events 按日志顺序排列的会话事件列表
     * @return 会话级汇总用量载荷；所有轮次均无用量记录时返回 null
     */
    private UsageUpdatePayload aggregateConversationUsage(List<SessionEvent> events) {
        AiTokenUsage total = null;
        for (SessionEvent event : events) {
            if (event.hasMessage() || !AiTurnRecordService.TURN_FINISHED_EVENT.equals(event.getType())) {
                continue;
            }
            AiTurnRecordService.ParsedTerminal terminal = AiTurnRecordService.parsePayload(event.getPayload());
            if (terminal == null || terminal.usage() == null || !terminal.usage().hasUsage()) {
                continue;
            }
            total = (total == null) ? terminal.usage() : total.accumulate(terminal.usage());
        }
        return UsageUpdatePayload.from(total);
    }

    /**
     * 将 Spring AI Session 的原始消息事件列表扁平化为前端可渲染的消息列表。
     * <p>
     * 处理以下消息类型：
     * <ul>
     *   <li>{@code USER} — 直接转为用户消息</li>
     *   <li>{@code ASSISTANT} — 有正文或 reasoning 时输出 AI 消息（reasoning 取原生
     *       {@code ReasoningPart} 文本拼接），再为每个 {@code ToolCall} 输出 pending 工具条目</li>
     *   <li>{@code TOOL} — 按 toolCallId 匹配并回填对应工具条目的执行结果（保持旧
     *       {@code toJson(responseData)} 带引号约定）并置为 done</li>
     *   <li>{@code SYSTEM} — 忽略（系统提示词不进入会话日志）</li>
     * </ul>
     * 另将 {@link AiTurnRecordService#TURN_FINISHED_EVENT} 还原为 {@code done} 记录，
     * 交由新前端展示轮次终态；旧前端会忽略该角色。
     *
     * @param events 按日志顺序（seq 升序）排列的消息事件列表
     * @return 扁平化的历史消息 VO 列表
     */
    private List<HistoryMessageVo> flattenMessages(List<SessionEvent> events) {
        List<HistoryMessageVo> result = new ArrayList<>();
        Map<String, HistoryMessageVo> pendingTools = new HashMap<>();

        for (SessionEvent event : events) {
            if (!event.hasMessage()) {
                if (AiTurnRecordService.TURN_FINISHED_EVENT.equals(event.getType())) {
                    AiTurnRecordService.ParsedTerminal terminal =
                            AiTurnRecordService.parsePayload(event.getPayload());
                    if (terminal != null) {
                        result.add(HistoryMessageVo.done(
                                terminal.status().name(), terminal.time(),
                                terminal.modelId(), terminal.reason(), terminal.groupDurations(),
                                UsageUpdatePayload.from(terminal.usage())));
                    }
                }
                continue;
            }
            Message message = event.getMessage();
            switch (message.getMessageType()) {
                case USER -> {
                    HistoryMessageVo userMessage = HistoryMessageVo.user(message.getText());
                    userMessage.setAttachments(MediaMessageSupport.getUserAttachments(message));
                    result.add(userMessage);
                }

                case ASSISTANT -> {
                    AssistantMessage assistant = (AssistantMessage) message;
                    // 1) 先输出 AI 正文与思考内容（reasoning 来自 Spring AI 原生 ReasoningPart）
                    String reasoning = assistant.getReasoning().stream()
                            .map(ReasoningPart::text)
                            .filter(Objects::nonNull)
                            .collect(Collectors.joining());
                    if (SfcStringUtils.hasText(assistant.getText()) || SfcStringUtils.hasText(reasoning)) {
                        result.add(HistoryMessageVo.ai(assistant.getText(), reasoning));
                    }

                    // 2) 再输出工具调用条目
                    for (AssistantMessage.ToolCall toolCall : assistant.getToolCalls()) {
                        HistoryMessageVo entry = HistoryMessageVo.tool(
                                toolCall.id(), toolCall.name(), toolCall.arguments(), "pending");
                        pendingTools.put(toolCall.id(), entry);
                        result.add(entry);
                    }
                }

                case TOOL -> {
                    if (message instanceof ToolResponseMessage toolResponseMessage) {
                        for (ToolResultPart part : toolResponseMessage.getResults()) {
                            ToolResponseMessage.ToolResponse response = part.toToolResponse();
                            HistoryMessageVo pending = pendingTools.get(response.id());
                            if (pending != null) {
                                pending.setResult(toJson(response.responseData()));
                                pending.setStatus("done");
                                List<MediaAttachmentVo> attachments = MediaMessageSupport.getToolAttachments(part);
                                if (!attachments.isEmpty()) {
                                    pending.setAttachments(attachments);
                                }
                            }
                        }
                    }
                }

                case SYSTEM -> {
                    // 系统提示词每次请求重新构造，不写入会话日志，异常情况下也忽略
                }
            }
        }

        return result;
    }

    /**
     * 将对象序列化为 JSON 字符串（保持旧约定：工具结果以 JSON 字符串字面量形式返回前端）。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串；序列化失败时返回 null
     */
    private String toJson(Object obj) {
        try {
            return SfcMapperHolder.mapper.writeValueAsString(obj);
        } catch (Exception e) {
            return null;
        }
    }
}
