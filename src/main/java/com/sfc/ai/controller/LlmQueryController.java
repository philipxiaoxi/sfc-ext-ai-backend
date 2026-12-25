package com.sfc.ai.controller;

import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.model.vo.ProviderVo;
import com.sfc.ai.model.vo.ProviderWithModelsVo;
import com.sfc.ai.service.LlmModelService;
import com.sfc.ai.service.LlmProviderService;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * AI 模型组合查询控制器
 */
@RestController
@RequestMapping("/api/ai/query")
public class LlmQueryController {

    @Autowired
    private LlmProviderService llmProviderService;

    @Autowired
    private LlmModelService llmModelService;

    /**
     * 查询所有公共（uid=0）和当前用户的模型提供商及其关联模型列表。
     * 仅允许已登录用户调用；响应中已排除 apiKey 等敏感信息字段，并按公共在前、个人在后排序。
     *
     * @return 提供商及其模型列表
     */
    @GetMapping("providersWithModels")
    public SfcJsonResult<List<ProviderWithModelsVo>> getProvidersWithModels() {
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }

        List<Long> uids = currentUid == SfcUserConstants.PUBLIC_USER_ID
                ? List.of(SfcUserConstants.PUBLIC_USER_ID)
                : List.of(SfcUserConstants.PUBLIC_USER_ID, currentUid);

        List<LlmProvider> providers = llmProviderService.findByUidIn(uids);

        if (providers.isEmpty()) {
            return SfcJsonResult.getInstance(List.of());
        }

        List<Long> providerIds = providers.stream()
                .map(LlmProvider::getId)
                .collect(Collectors.toList());

        List<LlmModel> models = llmModelService.findByProviderIds(providerIds);

        Map<Long, List<LlmModel>> modelMap = models.stream()
                .collect(Collectors.groupingBy(LlmModel::getLlmProviderId));

        // 公共提供商排在前面，个人提供商排在后面
        List<ProviderWithModelsVo> result = providers.stream()
                .sorted(Comparator.comparingInt(provider ->
                        Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(provider.getUid()) ? 0 : 1))
                .map(provider -> new ProviderWithModelsVo(
                        ProviderVo.from(provider),
                        modelMap.getOrDefault(provider.getId(), List.of()).stream()
                                .filter(model -> isAccessibleModel(model, provider, currentUid))
                                .collect(Collectors.toList())
                ))
                .collect(Collectors.toList());

        return SfcJsonResult.getInstance(result);
    }

    /**
     * 判断模型在对应提供商下是否对当前用户可见，防止异常归属数据越权暴露。
     *
     * @param model      模型实体
     * @param provider   关联提供商实体
     * @param currentUid 当前登录用户 ID
     * @return 可见返回 {@code true}，否则返回 {@code false}
     */
    private boolean isAccessibleModel(LlmModel model, LlmProvider provider, Long currentUid) {
        Long modelUid = model.getUid();
        if (modelUid == null || modelUid == SfcUserConstants.PUBLIC_USER_ID) {
            return Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(provider.getUid())
                    || currentUid.equals(provider.getUid());
        }
        return currentUid.equals(modelUid);
    }
}
