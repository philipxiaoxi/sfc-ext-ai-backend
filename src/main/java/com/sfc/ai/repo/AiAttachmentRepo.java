package com.sfc.ai.repo;

import com.sfc.ai.model.po.AiAttachment;
import com.sfc.cloud.data.repo.SfcBaseRepo;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * AI 对话附件元数据仓库。
 */
public interface AiAttachmentRepo extends SfcBaseRepo<AiAttachment> {

    /**
     * 按附件 ID 查询。
     *
     * @param attachmentKey 不透明附件 ID
     * @return 附件实体
     */
    Optional<AiAttachment> findByAttachmentKey(String attachmentKey);

    /**
     * 按附件 ID 查询并锁定，供首次发送绑定会话时避免并发归属串改。
     *
     * @param attachmentKey 不透明附件 ID
     * @return 附件实体
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AiAttachment a where a.attachmentKey = :attachmentKey")
    Optional<AiAttachment> findByAttachmentKeyForUpdate(@Param("attachmentKey") String attachmentKey);

    /**
     * 查询某个 AI 会话的全部附件，预留给后续按会话定位并清理附件。
     *
     * @param conversationId AI 会话 ID
     * @return 该会话绑定的附件列表
     */
    List<AiAttachment> findByConversationId(String conversationId);
}
