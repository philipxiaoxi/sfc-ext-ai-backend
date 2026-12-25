package com.sfc.ai.service;

import com.sfc.ai.model.po.AiConversation;
import com.sfc.ai.model.vo.ConversationHistoryVo;
import com.sfc.ai.model.vo.ToolCallDetailVo;
import com.sfc.cloud.data.service.SfcCrudService;
import com.sfc.common.exception.SfcJsonException;

import java.util.List;

/**
 * AI 对话记录服务接口。
 * <p>
 * {@link AiConversation} 继续作为会话目录元数据（标题、uid、updateAt、列表排序）的唯一来源；
 * 会话消息记忆由 Spring AI Session（{@code AI_SESSION}/{@code AI_SESSION_INDEX}/
 * {@code AI_SESSION_EVENT}）承载，本服务只负责目录维护与历史消息读取。
 */
public interface AiConversationService extends SfcCrudService<AiConversation> {

    /** 新建会话目录记录时使用的默认标题。 */
    String DEFAULT_TITLE = "新对话";

    /**
     * 按用户查询所有对话记录，按更新时间降序排列。
     *
     * @param uid 用户 ID
     * @return 对话记录列表
     */
    List<AiConversation> findByUidOrderByUpdateAtDesc(Long uid);

    /**
     * 按会话 ID 查询对话记录。
     *
     * @param conversationId 会话 ID
     * @return 对话记录，不存在时返回 null
     */
    AiConversation findByConversationId(String conversationId);

    /**
     * 确保指定会话的目录记录存在。
     * <p>
     * 已存在时直接返回既有记录（不修改 uid、标题等字段）；不存在时以默认标题
     * {@link #DEFAULT_TITLE} 创建记录，uid 取给定值并把 {@code updateAt} 置为当前时间。
     * 并发创建同一 conversationId 触发唯一约束时回读已存在的记录返回，不抛出唯一键异常。
     *
     * @param conversationId 会话 ID
     * @param uid            会话所属用户 uid；匿名连接可为 null
     * @return 已存在或新建的会话目录记录
     */
    AiConversation ensureConversation(String conversationId, Long uid);

    /**
     * 更新已有会话的标题（不新建记录、不覆盖 uid 等其他字段）。
     *
     * @param conversationId 会话 ID
     * @param title          新标题
     * @return true 表示已更新；false 表示会话目录记录不存在
     */
    boolean updateTitle(String conversationId, String title);

    /**
     * 刷新指定会话的 {@code updateAt} 为当前时间。
     *
     * @param conversationId 会话 ID
     */
    void updateUpdateAt(String conversationId);

    /**
     * 获取指定会话的完整历史消息记录。
     * <p>
     * 从 Spring AI Session 读取全量原始消息事件（仅 {@code EventType.MESSAGE}，排除合成消息，
     * 不使用压缩后的 active view），按事件顺序扁平化为前端可直接渲染的消息列表：USER 转为用户消息；
     * ASSISTANT 在存在正文或 reasoning 时输出 AI 消息，并为每个工具调用输出 pending 工具条目；
     * TOOL 按 toolCallId 回填结果并置为 done；SYSTEM 与空 AI 消息不输出。
     *
     * @param conversationId 会话 ID
     * @return 对话历史 VO
     * @throws SfcJsonException 若会话目录记录不存在
     */
    ConversationHistoryVo getConversationMessages(String conversationId);

    /**
     * 按会话 ID 与工具调用 ID 查询单次工具调用的完整详情（输入参数与执行结果）。
     *
     * @param conversationId 会话 ID
     * @param toolCallId     工具调用 ID
     * @return 工具调用详情 VO
     * @throws SfcJsonException 若会话不存在或未找到对应的工具调用记录
     */
    ToolCallDetailVo getToolCallDetail(String conversationId, String toolCallId);
}
