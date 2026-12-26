package com.sfc.ai.controller;

import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.service.LlmModelService;
import com.sfc.ai.service.LlmProviderService;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;

/**
 * 模型管理控制器
 */
@RestController
@RequestMapping("/api/ai/model")
public class LlmModelController {

    @Autowired
    private LlmModelService llmModelService;

    @Autowired
    private LlmProviderService llmProviderService;

    /**
     * 查询模型列表，可按提供商 ID 或用户 ID 过滤；公共（uid=0）或他人配置仅限管理员查询。
     *
     * @param providerId 可选，提供商 ID
     * @param uid        可选，用户 ID（未传且未传 providerId 时默认取当前登录用户）
     * @return 模型列表
     */
    @GetMapping("list")
    public SfcJsonResult<?> list(@RequestParam(required = false) Long providerId,
                                 @RequestParam(required = false) Long uid) {
        if (providerId != null) {
            LlmProvider provider = llmProviderService.findById(providerId);
            if (provider == null) {
                throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
            }
            SfcUIDValidator.validateWithException(provider.getUid(), true);
            return SfcJsonResult.getInstance(llmModelService.findByProviderId(providerId));
        }
        Long targetUid = uid != null ? uid : SfcCurrentUserSupport.getCurrentUid();
        if (targetUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        SfcUIDValidator.validateWithException(targetUid, true);
        return SfcJsonResult.getInstance(llmModelService.findByUid(targetUid));
    }

    /**
     * 根据 ID 查询模型
     */
    @GetMapping("get")
    public SfcJsonResult<?> get(@RequestParam Long id) {
        LlmModel model = llmModelService.findById(id);
        if (model == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }
        if (!SfcUIDValidator.validate(model.getUid(), true)) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        return SfcJsonResult.getInstance(model);
    }

    /**
     * 新增或修改模型。
     * 模型必须关联已存在的提供商，保存前校验该提供商写权限并将模型 uid 与提供商对齐；公共（uid=0）仅限管理员写入。
     *
     * @param model 模型实体
     * @return 保存后的模型实体
     */
    @PostMapping("save")
    public SfcJsonResult<?> save(@RequestBody LlmModel model) {
        LlmModel existing = null;
        if (model.getId() != null) {
            existing = llmModelService.findById(model.getId());
            if (existing == null) {
                throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
            }
            SfcUIDValidator.validateWithException(existing.getUid(), true);
        }
        if (model.getInputModalities() == null) {
            if (existing != null && existing.getInputModalities() != null) {
                // 旧版客户端未提交该字段时保留已有模态，显式空数组才表示清空
                model.setInputModalities(new ArrayList<>(existing.getInputModalities()));
            } else {
                model.setInputModalities(new ArrayList<>());
            }
        }
        Long providerId = model.getLlmProviderId();
        if (providerId == null || providerId == 0L) {
            throw new SfcJsonException(400, "模型必须关联有效的提供商");
        }
        LlmProvider provider = llmProviderService.findById(providerId);
        if (provider == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }
        SfcUIDValidator.validateWithException(provider.getUid(), true);
        model.setUid(provider.getUid());
        llmModelService.save(model);
        return SfcJsonResult.getInstance(model);
    }

    /**
     * 删除模型
     */
    @PostMapping("delete")
    public SfcJsonResult<?> delete(@RequestParam Long id) {
        LlmModel model = llmModelService.findById(id);
        if (model != null) {
            SfcUIDValidator.validateWithException(model.getUid(), true);
            llmModelService.delete(id);
        }
        return SfcJsonResult.emptySuccess();
    }

    /**
     * 根据提供商 ID 删除所有关联模型。
     * 删除前校验目标提供商的写权限，公共（uid=0）仅限管理员操作。
     *
     * @param providerId 提供商 ID
     * @return 操作结果
     */
    @PostMapping("deleteByProviderId")
    public SfcJsonResult<?> deleteByProviderId(@RequestParam Long providerId) {
        LlmProvider provider = llmProviderService.findById(providerId);
        if (provider == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }
        SfcUIDValidator.validateWithException(provider.getUid(), true);
        llmModelService.deleteByProviderId(providerId);
        return SfcJsonResult.emptySuccess();
    }
}
