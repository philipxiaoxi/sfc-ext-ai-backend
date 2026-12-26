package com.sfc.ai.model.vo;

import com.sfc.ai.model.chat.payload.UsageUpdatePayload;
import com.sfc.ai.model.media.MediaAttachmentVo;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 历史消息 VO，可覆盖所有消息角色类型。
 * <p>
 * 不同角色的字段使用情况：
 * <ul>
 *   <li>{@link #ROLE_USER} — {@link #content}</li>
 *   <li>{@link #ROLE_AI} — {@link #content}、{@link #reasoningContent}</li>
 *   <li>{@link #ROLE_TOOL} — {@link #id}、{@link #name}、{@link #arguments}、{@link #result}、{@link #status}</li>
 *   <li>{@link #ROLE_DONE} — {@link #status}、{@link #time}、{@link #modelId}、{@link #reason}、{@link #groupDurations}</li>
 * </ul>
 * {@link #ROLE_DONE} 是旧客户端会忽略的附加结束记录，用于恢复一轮处理的终态与耗时。
 */
@Getter
@Setter
public class HistoryMessageVo {

    /** 用户消息角色。 */
    public static final String ROLE_USER = "user";

    /** AI 助手消息角色。 */
    public static final String ROLE_AI = "ai";

    /** 工具调用消息角色。 */
    public static final String ROLE_TOOL = "tool";

    /** 轮次结束记录角色。 */
    public static final String ROLE_DONE = "done";

    /**
     * 消息角色，取值仅允许使用以下字符串常量：
     * <ul>
     *   <li>{@link #ROLE_USER}：用户消息</li>
     *   <li>{@link #ROLE_AI}：AI 助手消息</li>
     *   <li>{@link #ROLE_TOOL}：工具调用消息</li>
     *   <li>{@link #ROLE_DONE}：轮次结束记录</li>
     * </ul>
     */
    private String role;

    /** 消息文本内容（user / ai） */
    private String content;

    /** 推理思考内容（ai） */
    private String reasoningContent;

    /** 工具调用 ID（tool） */
    private String id;

    /** 工具名称（tool） */
    private String name;

    /** 工具参数 JSON 字符串（tool） */
    private String arguments;

    /** 工具执行结果（tool） */
    private String result;

    /** 工具调用状态（tool）或轮次终态（done） */
    private String status;

    /** 轮次耗时（毫秒，done） */
    private Long time;

    /** 模型标识（done） */
    private String modelId;

    /** 结束原因（done） */
    private String reason;

    /** 各连续思考/工具折叠组的耗时（毫秒，done），按发生顺序排列 */
    private List<Long> groupDurations;

    /** 本轮 Token 用量与最新上下文快照（done），缺失时为 null */
    private UsageUpdatePayload usage;

    /** 该用户消息或工具调用直接送入模型的媒体附件；仅用户消息与工具条目可能携带 */
    private List<MediaAttachmentVo> attachments;

    public static HistoryMessageVo user(String content) {
        HistoryMessageVo vo = new HistoryMessageVo();
        vo.setRole(ROLE_USER);
        vo.setContent(content);
        return vo;
    }

    public static HistoryMessageVo ai(String content, String reasoningContent) {
        HistoryMessageVo vo = new HistoryMessageVo();
        vo.setRole(ROLE_AI);
        vo.setContent(content);
        vo.setReasoningContent(reasoningContent);
        return vo;
    }

    public static HistoryMessageVo tool(String id, String name, String arguments, String status) {
        HistoryMessageVo vo = new HistoryMessageVo();
        vo.setRole(ROLE_TOOL);
        vo.setId(id);
        vo.setName(name);
        vo.setArguments(arguments);
        vo.setStatus(status);
        return vo;
    }

    /**
     * 创建一轮 AI 处理的结束记录。
     *
     * @param status         轮次终态名称
     * @param time           耗时（毫秒）
     * @param modelId        模型标识
     * @param reason         结束原因
     * @param groupDurations 各连续思考/工具折叠组的耗时（毫秒）
     * @param usage          本轮冻结的 Token 用量与最新上下文快照，缺失时可为 null
     * @return 历史结束记录
     */
    public static HistoryMessageVo done(String status, Long time, String modelId, String reason,
                                        List<Long> groupDurations, UsageUpdatePayload usage) {
        HistoryMessageVo vo = new HistoryMessageVo();
        vo.setRole(ROLE_DONE);
        vo.setStatus(status);
        vo.setTime(time);
        vo.setModelId(modelId);
        vo.setReason(reason);
        vo.setGroupDurations(groupDurations);
        vo.setUsage(usage);
        return vo;
    }
}
