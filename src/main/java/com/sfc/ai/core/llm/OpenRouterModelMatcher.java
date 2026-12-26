package com.sfc.ai.core.llm;

import com.sfc.common.utils.SfcStringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * OpenRouter 模型元数据与提供商模型 ID 的保守匹配器。
 * <p>
 * 先按完整 ID 精确匹配，再按去掉第一个厂商前缀后的唯一短名匹配；大小写敏感，
 * 不删除冒号变体，出现多候选或同一完整 ID 的冲突元数据时视为未匹配。
 */
public class OpenRouterModelMatcher {

    /**
     * 完整 ID 到匹配状态的映射
     */
    private final Map<String, MatchState> statesById = new LinkedHashMap<>();

    /**
     * 去掉第一个厂商前缀后的短名到完整 ID 列表的映射
     */
    private final Map<String, List<String>> idsByShortName = new LinkedHashMap<>();

    /**
     * 使用 OpenRouter 元数据列表构建匹配索引。
     *
     * @param metadataList OpenRouter 模型元数据列表
     */
    public OpenRouterModelMatcher(List<OpenRouterModelMetadata> metadataList) {
        if (metadataList == null) {
            return;
        }
        Map<String, List<OpenRouterModelMetadata>> grouped = new LinkedHashMap<>();
        for (OpenRouterModelMetadata metadata : metadataList) {
            if (metadata == null || !SfcStringUtils.hasText(metadata.getId())) {
                continue;
            }
            String id = metadata.getId().trim();
            List<String> modalities = metadata.getInputModalities() == null
                    ? new ArrayList<>()
                    : new ArrayList<>(metadata.getInputModalities());
            grouped.computeIfAbsent(id, _ -> new ArrayList<>())
                    .add(new OpenRouterModelMetadata(id, metadata.getContextLength(), modalities));
        }
        for (Map.Entry<String, List<OpenRouterModelMetadata>> entry : grouped.entrySet()) {
            List<OpenRouterModelMetadata> items = entry.getValue();
            OpenRouterModelMetadata first = items.getFirst();
            boolean valid = true;
            for (int i = 1; i < items.size(); i++) {
                if (!sameMetadata(first, items.get(i))) {
                    valid = false;
                    break;
                }
            }
            statesById.put(entry.getKey(), new MatchState(first, valid));
            String shortName = shortNameOf(entry.getKey());
            if (SfcStringUtils.hasText(shortName)) {
                idsByShortName.computeIfAbsent(shortName, _ -> new ArrayList<>()).add(entry.getKey());
            }
        }
    }

    /**
     * 为提供商模型 ID 查找对应的 OpenRouter 元数据。
     *
     * @param modelId 提供商返回的模型 ID
     * @return 无歧义匹配时返回元数据，否则返回空
     */
    public Optional<OpenRouterModelMetadata> match(String modelId) {
        if (!SfcStringUtils.hasText(modelId)) {
            return Optional.empty();
        }
        String normalizedId = modelId.trim();
        MatchState exact = statesById.get(normalizedId);
        if (exact != null) {
            return exact.valid ? Optional.of(exact.metadata) : Optional.empty();
        }
        String shortName = shortNameOf(normalizedId);
        if (!SfcStringUtils.hasText(shortName)) {
            return Optional.empty();
        }
        List<String> candidateIds = idsByShortName.get(shortName);
        if (candidateIds == null || candidateIds.size() != 1) {
            return Optional.empty();
        }
        MatchState candidate = statesById.get(candidateIds.getFirst());
        if (candidate == null || !candidate.valid) {
            return Optional.empty();
        }
        return Optional.of(candidate.metadata);
    }

    /**
     * 去掉第一个 '/' 及其之前的厂商前缀。
     *
     * @param modelId 已清理首尾空白的模型 ID
     * @return 短名；没有 '/' 时返回原值
     */
    private static String shortNameOf(String modelId) {
        int slashIndex = modelId.indexOf('/');
        return slashIndex >= 0 ? modelId.substring(slashIndex + 1) : modelId;
    }

    /**
     * 判断两份元数据的上下文长度与输入模态是否完全相同。
     *
     * @param left  元数据一
     * @param right 元数据二
     * @return 完全相同返回 true
     */
    private static boolean sameMetadata(OpenRouterModelMetadata left, OpenRouterModelMetadata right) {
        return Objects.equals(left.getContextLength(), right.getContextLength())
                && Objects.equals(left.getInputModalities(), right.getInputModalities());
    }

    /**
     * 单个完整 ID 的匹配状态。
     *
     * @param metadata 首次出现的元数据
     * @param valid    该 ID 是否无冲突
     */
    private record MatchState(OpenRouterModelMetadata metadata, boolean valid) {
    }
}
