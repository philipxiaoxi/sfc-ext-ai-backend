package com.sfc.ai.core.session;

import com.sfc.ai.constant.AiTurnStatus;
import com.sfc.ai.model.chat.session.AiTokenUsage;
import com.sfc.ai.model.chat.session.AiTurnTerminal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 处理轮次结束记录的读写约定。
 *
 * <p>轮次终态通过 Spring AI Session 的应用事件保存，不进入模型提示上下文，
 * 也不需要新增业务表。历史读取方将事件载荷还原为前端可识别的 {@code done} 条目。
 */
@Slf4j
public class AiTurnRecordService {

    /** 记录轮次正常结束、停止、失败或中断的事件类型。 */
    public static final EventType TURN_FINISHED_EVENT = EventType.of("AI_TURN_FINISHED");

    /** Spring AI 会话服务，用于向指定会话日志追加事件。 */
    private final SessionService sessionService;

    /**
     * 创建轮次结束记录服务。
     *
     * @param sessionService Spring AI 会话服务
     */
    public AiTurnRecordService(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /**
     * 追加一次轮次结束事件。
     *
     * <p>历史记录属于附加能力：写入失败只记录日志，不能阻断正常回复、停止确认或错误提示。
     *
     * @param conversationId 会话 ID
     * @param terminal       已冻结的轮次结果快照
     */
    public void recordFinished(String conversationId, AiTurnTerminal terminal) {
        if (conversationId == null || conversationId.isBlank() || terminal == null) {
            return;
        }
        try {
            SessionEvent.Builder builder = SessionEvent.builder()
                    .sessionId(conversationId)
                    .type(TURN_FINISHED_EVENT)
                    .timestamp(Instant.now())
                    .payload("status", terminal.status().name())
                    .payload("time", terminal.durationMs())
                    .payload("groupDurations", terminal.groupDurations());
            if (terminal.modelId() != null) {
                builder.payload("modelId", terminal.modelId());
            }
            if (terminal.reason() != null) {
                builder.payload("reason", terminal.reason());
            }
            if (terminal.usage() != null && terminal.usage().hasUsage()) {
                Map<String, Object> usageMap = new LinkedHashMap<>();
                usageMap.put("inputTokens", terminal.usage().inputTokens());
                usageMap.put("cachedInputTokens", terminal.usage().cachedInputTokens());
                usageMap.put("outputTokens", terminal.usage().outputTokens());
                usageMap.put("contextTokens", terminal.usage().contextTokens());
                builder.payload("usage", usageMap);
            }
            sessionService.appendEvent(builder.build());
        } catch (Exception e) {
            log.warn("写入 AI 轮次结束记录失败，conversationId={}，status={}",
                    conversationId, terminal.status(), e);
        }
    }

    /**
     * 从历史事件载荷解析轮次结束信息。
     *
     * @param payload 结束事件载荷
     * @return 解析后的终态信息；载荷不完整时返回 null
     */
    public static ParsedTerminal parsePayload(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        AiTurnStatus status = parseStatus(payload.get("status"));
        if (status == null) {
            return null;
        }
        Long time = parseNonNegativeLong(payload.get("time"));
        return new ParsedTerminal(status, time, stringValue(payload.get("modelId")),
                stringValue(payload.get("reason")),
                parseGroupDurations(payload.get("groupDurations")),
                parseUsage(payload.get("usage")));
    }

    /**
     * 解析事件载荷中的 Token 用量快照。
     *
     * @param rawValue 载荷中的原始 usage 对象
     * @return 解析后的用量快照；字段缺失、格式异常或全为 0 时返回 null
     */
    private static AiTokenUsage parseUsage(Object rawValue) {
        if (!(rawValue instanceof Map<?, ?> map)) {
            return null;
        }
        Long inputTokens = parseNonNegativeLong(map.get("inputTokens"));
        Long cachedInputTokens = parseNonNegativeLong(map.get("cachedInputTokens"));
        Long outputTokens = parseNonNegativeLong(map.get("outputTokens"));
        Long contextTokens = parseNonNegativeLong(map.get("contextTokens"));
        if (inputTokens == null && cachedInputTokens == null && outputTokens == null && contextTokens == null) {
            return null;
        }
        AiTokenUsage usage = new AiTokenUsage(
                inputTokens == null ? 0L : inputTokens,
                cachedInputTokens == null ? 0L : cachedInputTokens,
                outputTokens == null ? 0L : outputTokens,
                contextTokens == null ? 0L : contextTokens
        );
        return usage.hasUsage() ? usage : null;
    }

    /**
     * 将载荷中的非负毫秒值转换为 Long。
     *
     * @param rawValue 原始数值或数字字符串
     * @return 非负毫秒值；缺失或损坏时返回 null
     */
    private static Long parseNonNegativeLong(Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof Number number) {
            return Math.max(0, number.longValue());
        }
        try {
            return Math.max(0, Long.parseLong(String.valueOf(rawValue)));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * 解析按顺序保存的折叠组耗时列表。
     *
     * @param rawValue 事件载荷中的原始列表
     * @return 非负耗时列表；字段缺失或格式损坏时返回空列表
     */
    private static List<Long> parseGroupDurations(Object rawValue) {
        if (!(rawValue instanceof Collection<?> values)) {
            return List.of();
        }
        List<Long> durations = new ArrayList<>(values.size());
        for (Object value : values) {
            Long duration = parseNonNegativeLong(value);
            if (duration == null) {
                // 任一分组耗时损坏会使索引错位，整份分组列表按不可用处理，避免展示错组数据。
                return List.of();
            }
            durations.add(duration);
        }
        return List.copyOf(durations);
    }

    /**
     * 将事件载荷中的状态名转换为枚举。
     *
     * @param rawStatus 原始状态值
     * @return 终态枚举；无法识别时返回 null
     */
    private static AiTurnStatus parseStatus(Object rawStatus) {
        if (rawStatus == null) {
            return null;
        }
        try {
            return AiTurnStatus.valueOf(String.valueOf(rawStatus));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 将可选载荷字段转换为字符串。
     *
     * @param value 原始值
     * @return 字符串或 null
     */
    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 已解析的历史轮次终态。
     *
     * @param status         终态
     * @param time           耗时（毫秒），缺失时为 null
     * @param modelId        模型标识，缺失时为 null
     * @param reason         结束原因，缺失时为 null
     * @param groupDurations 各连续思考/工具折叠组的耗时（毫秒）
     * @param usage          本轮冻结的 Token 用量与末次上下文快照，缺失时为 null
     */
    public record ParsedTerminal(AiTurnStatus status, Long time, String modelId, String reason,
                                 List<Long> groupDurations, AiTokenUsage usage) {
    }
}
