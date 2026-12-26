package com.sfc.ai.core.llm;

import com.sfc.ai.model.param.LlmModelDiscoverParam;
import com.sfc.ai.model.vo.LlmModelDiscoveryItemVo;
import com.sfc.ai.model.vo.LlmModelDiscoveryResultVo;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 编排 LLM 提供商模型发现、OpenRouter 元数据匹配与结果组装。
 */
@RequiredArgsConstructor
public class LlmModelDiscoveryService {

    /**
     * 提供商模型列表客户端
     */
    private final LlmModelListClient modelListClient;

    /**
     * 模型元数据缓存服务
     */
    private final LlmModelMetadataCacheService metadataCacheService;

    /**
     * 获取提供商模型列表，并使用 OpenRouter 元数据补充上下文长度与输入模态。
     *
     * @param param                当前表单草稿的连接配置
     * @param bypassPrivateNetwork 是否豁免内网地址限制
     * @return 模型发现结果
     */
    public LlmModelDiscoveryResultVo discoverModels(LlmModelDiscoverParam param, boolean bypassPrivateNetwork) {
        List<String> modelIds = modelListClient.fetchModelIds(param, bypassPrivateNetwork);
        Optional<List<OpenRouterModelMetadata>> metadataOptional = metadataCacheService.getMetadataModels();
        boolean metadataAvailable = metadataOptional.isPresent();
        OpenRouterModelMatcher matcher = new OpenRouterModelMatcher(metadataOptional.orElse(List.of()));

        List<LlmModelDiscoveryItemVo> items = new ArrayList<>();
        for (String modelId : modelIds) {
            Optional<OpenRouterModelMetadata> metadata = matcher.match(modelId);
            if (metadata.isPresent()) {
                List<String> modalities = metadata.get().getInputModalities() == null
                        ? new ArrayList<>()
                        : new ArrayList<>(metadata.get().getInputModalities());
                items.add(new LlmModelDiscoveryItemVo(
                        modelId,
                        metadata.get().getContextLength(),
                        modalities,
                        true
                ));
            } else {
                items.add(new LlmModelDiscoveryItemVo(
                        modelId,
                        null,
                        new ArrayList<>(),
                        false
                ));
            }
        }

        LlmModelDiscoveryResultVo result = new LlmModelDiscoveryResultVo();
        result.setModels(items);
        result.setOpenRouterAvailable(metadataAvailable);
        result.setMetadataWarning(metadataAvailable
                ? null
                : "OpenRouter 模型元数据暂时不可用，以下仍为提供商返回的全部模型，可正常添加");
        return result;
    }
}
