package com.sfc.ai.core.session;

import com.sfc.common.utils.SfcStringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 会话悬空工具调用的即时补偿器（基于 Spring AI Session API）。
 * <p>
 * 当 LLM 响应流或工具调用被 STOP / 连接关闭中断时，会话日志中可能残留
 * “带 toolCalls 的 assistant 消息缺少对应 tool 结果消息”的尾部序列。
 * 该序列在后续请求中会触发 LLM API 的 400 校验错误（带 tool_calls 的 assistant
 * 消息之后必须紧跟每个 tool_call_id 对应的 role=tool 消息）。
 * <p>
 * 本类从会话 active view 的最新一条非 SYSTEM 消息出发：若其为带 toolCalls 的
 * assistant 消息，则为每个 toolCall 构造内容为 {@link #CANCELLED_TOOL_RESULT} 的
 * {@link ToolResponseMessage}，并通过 {@link SessionService#getEventVersion(String)} +
 * {@link SessionService#appendEvents(String, List, long)} 的版本校验（CAS）追加为一条
 * MESSAGE/TOOL 事件。日志版本在读写之间变化时重试少量次数；仍失败或出现异常仅记录
 * WARN，交由下一轮 {@code SessionTurnAdvisor} 的 {@code UNANSWERED_TOOL_RESULT}
 * 占位兜底，不会与官方补答重复（任一方写入后，最新消息不再是悬空 toolCalls）。
 * <p>
 * 补偿事件 id 取原 assistant 事件 id 加 {@code -cancelled} 后缀，保证同一悬空回复的
 * 补偿幂等且不与官方 {@code -unanswered}/{@code -results} 事件冲突。
 */
@Slf4j
public class SessionToolCallCompensator {

    /** 被中断的工具调用的占位结果文本，与旧实现的中文补偿文案保持一致。 */
    public static final String CANCELLED_TOOL_RESULT = "工具调用已被用户中断";

    /** CAS 追加补偿事件的最大尝试次数。 */
    private static final int MAX_ATTEMPTS = 3;

    /** 补偿事件 id 相对原悬空 assistant 事件 id 的后缀。 */
    private static final String CANCELLED_EVENT_ID_SUFFIX = "-cancelled";

    /** Spring AI 会话服务，用于读取事件版本、active view 与写入补偿事件。 */
    private final SessionService sessionService;

    /**
     * 创建会话悬空工具调用补偿器。
     *
     * @param sessionService Spring AI 会话服务
     */
    public SessionToolCallCompensator(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /**
     * 对指定会话尾部悬空的工具调用做即时补偿。
     * <p>
     * 仅当 active view 的最新一条非 SYSTEM 消息是带 toolCalls 的 assistant 消息时，才
     * 追加一条包含全部 toolCall 占位结果的 {@link ToolResponseMessage} 事件。若最新消息
     * 已有工具结果、会话不存在或无事件，则不做任何操作。失败仅记录 WARN，不向调用方抛出。
     *
     * @param conversationId 会话 ID；为空时无操作
     */
    public void compensate(String conversationId) {
        if (!SfcStringUtils.hasText(conversationId)) {
            return;
        }
        try {
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                // 先读版本，再读日志：appendEvents 只在日志未被其他写入者推进时生效
                long version = sessionService.getEventVersion(conversationId);
                SessionEvent dangling = newestConversationEvent(conversationId);
                if (dangling == null || !dangling.hasToolCalls()) {
                    return;
                }
                List<AssistantMessage.ToolCall> toolCalls = ((AssistantMessage) dangling.getMessage()).getToolCalls();
                if (toolCalls.isEmpty()) {
                    return;
                }
                List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>(toolCalls.size());
                for (AssistantMessage.ToolCall toolCall : toolCalls) {
                    responses.add(new ToolResponseMessage.ToolResponse(
                            toolCall.id(), toolCall.name(), CANCELLED_TOOL_RESULT));
                }
                SessionEvent compensation = SessionEvent.builder()
                        .id(dangling.getId() + CANCELLED_EVENT_ID_SUFFIX)
                        .sessionId(conversationId)
                        .message(ToolResponseMessage.builder()
                                .responses(responses)
                                .metadata(Map.of())
                                .build())
                        .build();
                if (sessionService.appendEvents(conversationId, List.of(compensation), version)) {
                    log.debug("会话 {} 已补偿 {} 条被中断的工具调用结果", conversationId, responses.size());
                    return;
                }
            }
            log.warn("补偿会话 {} 被中断的工具调用失败：事件日志持续变化，将由下一轮 SessionTurnAdvisor 兜底",
                    conversationId);
        } catch (RuntimeException e) {
            log.warn("补偿会话 {} 被中断的工具调用失败，将由下一轮 SessionTurnAdvisor 兜底: {}",
                    conversationId, e.getMessage());
        }
    }

    /**
     * 读取 active view 中最新的非 SYSTEM 消息事件。
     * <p>
     * 使用 {@link EventFilter#active()} 的最新一条窗口（与 {@code SessionTurnAdvisor}
     * 判定“未回答工具调用”的口径一致），并从结果尾部向前跳过 SYSTEM 消息。
     *
     * @param conversationId 会话 ID
     * @return 最新的非 SYSTEM 会话消息事件；不存在时返回 {@code null}
     */
    private SessionEvent newestConversationEvent(String conversationId) {
        List<SessionEvent> events = sessionService.getEvents(conversationId,
                EventFilter.active().toBuilder().lastN(1).build());
        for (int i = events.size() - 1; i >= 0; i--) {
            SessionEvent event = events.get(i);
            if (event.hasMessage() && event.getMessageType() != MessageType.SYSTEM) {
                return event;
            }
        }
        return null;
    }
}
