package com.sfc.ai.repo;

import com.sfc.ai.model.po.AiConversation;
import com.sfc.cloud.data.repo.SfcBaseRepo;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;
import java.util.Optional;

/**
 * AI 对话记录数据仓库。
 */
public interface AiConversationRepo extends SfcBaseRepo<AiConversation> {
    /**
     * 按会话 ID 查询对话记录（conversationId 具有唯一索引）。
     *
     * @param conversationId 会话 ID
     * @return 对话记录
     */
    Optional<AiConversation> findByConversationId(String conversationId);

    /**
     * 按用户查询所有对话记录，按更新时间降序排列。
     *
     * @param uid 用户 ID
     * @return 对话记录列表
     */
    @Query("SELECT t FROM AiConversation t WHERE t.uid = :uid ORDER BY t.updateAt DESC")
    List<AiConversation> findByUidOrderByUpdateAtDesc(@Param("uid") Long uid);

    /**
     * 按会话 ID 更新最后用户消息时间。
     *
     * @param conversationId 会话 ID
     * @param updateAt       最后用户消息时间
     */
    @Transactional
    @Modifying
    @Query("UPDATE AiConversation t SET t.updateAt = :updateAt WHERE t.conversationId = :conversationId")
    void updateUpdateAtByConversationId(@Param("conversationId") String conversationId,
                                        @Param("updateAt") Date updateAt);

    /**
     * 按会话 ID 仅更新标题（不覆盖 uid、updateAt 等其他字段）。
     *
     * @param conversationId 会话 ID
     * @param title          新标题
     * @return 受影响的行数；0 表示会话目录记录不存在
     */
    @Transactional
    @Modifying
    @Query("UPDATE AiConversation t SET t.title = :title WHERE t.conversationId = :conversationId")
    int updateTitleByConversationId(@Param("conversationId") String conversationId,
                                    @Param("title") String title);

}
