package com.sfc.ai.core.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.sfc.ai.config.AiLlmProperties;
import com.sfc.ai.model.po.LlmModelMetadataCache;
import com.sfc.ai.repo.LlmModelMetadataCacheRepo;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 负责 LLM 模型元数据快照的数据库缓存、TTL 判断与过期刷新。
 */
@Slf4j
@RequiredArgsConstructor
public class LlmModelMetadataCacheService {

    /**
     * 单行缓存表的固定主键
     */
    private static final long CACHE_ID = 1L;

    /**
     * 缓存表数据仓库
     */
    private final LlmModelMetadataCacheRepo cacheRepo;

    /**
     * OpenRouter 元数据远端客户端
     */
    private final OpenRouterModelMetadataClient metadataClient;

    /**
     * LLM 相关配置属性
     */
    private final AiLlmProperties properties;

    /**
     * 同一服务实例内的刷新互斥锁，避免并发击穿
     */
    private final Object refreshMonitor = new Object();

    /**
     * 获取可用的模型元数据快照。
     * <p>
     * 优先使用未过期数据库缓存；过期或缺失时尝试刷新。刷新失败时若存在旧快照则继续返回旧快照，
     * 仅在完全没有可用快照时返回空。
     *
     * @return 模型元数据列表；完全不可用时为空
     */
    public Optional<List<OpenRouterModelMetadata>> getMetadataModels() {
        long now = System.currentTimeMillis();
        LlmModelMetadataCache cached = cacheRepo.findById(CACHE_ID).orElse(null);
        List<OpenRouterModelMetadata> snapshot = readSnapshot(cached);
        if (snapshot != null && isFresh(cached, now)) {
            return Optional.of(snapshot);
        }

        synchronized (refreshMonitor) {
            now = System.currentTimeMillis();
            cached = cacheRepo.findById(CACHE_ID).orElse(cached);
            snapshot = readSnapshot(cached);
            if (snapshot != null && isFresh(cached, now)) {
                return Optional.of(snapshot);
            }
            try {
                List<OpenRouterModelMetadata> fresh = metadataClient.fetchModels();
                if (fresh == null || fresh.isEmpty()) {
                    throw new IllegalStateException("OpenRouter 模型列表为空");
                }
                now = System.currentTimeMillis();
                return Optional.of(storeFreshSnapshot(fresh, now, cached));
            } catch (Exception e) {
                now = System.currentTimeMillis();
                if (snapshot != null) {
                    log.warn("[LLM模型元数据] 刷新 OpenRouter 模型元数据失败，继续使用旧快照: cacheAgeMs={}, reason={}",
                            cacheAgeMillis(now, cached), describeFailure(e));
                    return Optional.of(snapshot);
                }
                log.warn("[LLM模型元数据] 获取 OpenRouter 模型元数据失败，且没有可用的缓存快照: {}", describeFailure(e));
                return Optional.empty();
            }
        }
    }

    /**
     * 判断缓存是否在 TTL 内。
     *
     * @param cache 缓存实体
     * @param now   当前毫秒时间戳
     * @return 未过期返回 true
     */
    private boolean isFresh(LlmModelMetadataCache cache, long now) {
        if (cache == null || cache.getFetchedAt() == null) {
            return false;
        }
        Duration ttl = properties.getOpenRouterCacheTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            return false;
        }
        return now - cache.getFetchedAt() < ttl.toMillis();
    }

    /**
     * 读取并解析缓存快照，无法解析或为空时返回 null。
     *
     * @param cache 缓存实体，可为 null
     * @return 模型元数据列表或 null
     */
    private List<OpenRouterModelMetadata> readSnapshot(LlmModelMetadataCache cache) {
        if (cache == null || !SfcStringUtils.hasText(cache.getSnapshotJson())) {
            return null;
        }
        try {
            List<OpenRouterModelMetadata> snapshot = SfcMapperHolder.mapper.readValue(
                    cache.getSnapshotJson(),
                    new TypeReference<>() {
                    });
            if (snapshot == null || snapshot.isEmpty()) {
                return null;
            }
            return snapshot;
        } catch (Exception e) {
            log.warn("[LLM模型元数据] 缓存快照解析失败，将尝试重新获取: reason={}", describeFailure(e));
            return null;
        }
    }

    /**
     * 持久化新的快照；若多实例并发写入冲突则优先读取已落库的最新快照。
     *
     * @param fresh     新拉取的元数据列表
     * @param fetchedAt 成功拉取时间
     * @param previous  写入前读取的旧缓存，可为 null
     * @return 最终可用的模型元数据列表
     */
    private List<OpenRouterModelMetadata> storeFreshSnapshot(List<OpenRouterModelMetadata> fresh,
                                                             long fetchedAt,
                                                             LlmModelMetadataCache previous) {
        String snapshotJson;
        try {
            snapshotJson = SfcMapperHolder.mapper.writeValueAsString(fresh);
        } catch (Exception e) {
            log.warn("[LLM模型元数据] 缓存快照序列化失败，本次仍返回已获取的元数据: reason={}", describeFailure(e));
            return fresh;
        }
        LlmModelMetadataCache entity = previous == null ? new LlmModelMetadataCache() : previous;
        entity.setId(CACHE_ID);
        entity.setSnapshotJson(snapshotJson);
        entity.setFetchedAt(fetchedAt);
        try {
            cacheRepo.saveAndFlush(entity);
            return fresh;
        } catch (RuntimeException e) {
            log.warn("[LLM模型元数据] 写入缓存快照失败，尝试读取已落库的最新快照: reason={}", describeFailure(e));
            try {
                List<OpenRouterModelMetadata> latest = readSnapshot(cacheRepo.findById(CACHE_ID).orElse(null));
                if (latest != null) {
                    return latest;
                }
            } catch (RuntimeException reloadError) {
                log.warn("[LLM模型元数据] 读取最新缓存快照也失败，本次仍返回已获取的元数据: reason={}",
                        describeFailure(reloadError));
            }
            return fresh;
        }
    }

    /**
     * 计算缓存年龄（毫秒）。
     *
     * @param now      当前时间
     * @param cache    缓存实体，可为 null
     * @return 非负缓存年龄；无法计算时返回 -1
     */
    private static long cacheAgeMillis(long now, LlmModelMetadataCache cache) {
        if (cache == null || cache.getFetchedAt() == null) {
            return -1;
        }
        return Math.max(0L, now - cache.getFetchedAt());
    }

    /**
     * 生成不包含敏感信息的失败原因文本。
     *
     * @param error 异常
     * @return 异常类型与消息
     */
    private static String describeFailure(Exception error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (SfcStringUtils.hasText(message) ? ": " + message : "");
    }
}
