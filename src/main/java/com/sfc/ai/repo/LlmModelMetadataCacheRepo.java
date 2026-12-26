package com.sfc.ai.repo;

import com.sfc.ai.model.po.LlmModelMetadataCache;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * LLM 模型元数据缓存快照的数据仓库。
 */
public interface LlmModelMetadataCacheRepo extends JpaRepository<LlmModelMetadataCache, Long> {
}
