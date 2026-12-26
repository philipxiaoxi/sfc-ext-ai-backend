package com.sfc.ai.model.po;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

/**
 * LLM 模型元数据的共享缓存快照。
 * <p>
 * 表中只维护固定主键的一行，保存最近一次成功获取的 OpenRouter 元数据快照。
 */
@Getter
@Setter
@Entity
@Table(name = "ai_llm_model_metadata_cache")
public class LlmModelMetadataCache {

    /**
     * 固定缓存行主键
     */
    @Id
    private Long id;

    /**
     * 归一化后的模型元数据快照 JSON
     */
    @Column(name = "snapshot_json", columnDefinition = "text")
    private String snapshotJson;

    /**
     * 最近一次成功拉取的毫秒时间戳
     */
    @Column(name = "fetched_at")
    private Long fetchedAt;

    /**
     * 乐观锁版本号，避免多实例刷新时旧响应覆盖新快照
     */
    @Version
    @Column(name = "version")
    private Long version;
}
