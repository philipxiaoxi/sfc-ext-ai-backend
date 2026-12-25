package com.sfc.ai.controller;

import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.service.LlmProviderService;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * 模型提供商管理控制器
 */
@RestController
@RequestMapping("/api/ai/provider")
public class LlmProviderController {

    @Autowired
    private LlmProviderService llmProviderService;

    /**
     * 查询指定用户的提供商列表；未指定 uid 时默认查询当前登录用户。
     * 查询公共（uid=0）或他人提供商时仅限管理员。
     *
     * @param uid 可选，目标用户 ID（0 表示公共提供商）
     * @return 提供商列表
     */
    @GetMapping("list")
    public SfcJsonResult<?> list(@RequestParam(required = false) Long uid) {
        Long targetUid = uid != null ? uid : SfcCurrentUserSupport.getCurrentUid();
        if (targetUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        SfcUIDValidator.validateWithException(targetUid, true);
        return SfcJsonResult.getInstance(llmProviderService.findByUid(targetUid));
    }

    /**
     * 根据 ID 查询提供商
     */
    @GetMapping("get")
    public SfcJsonResult<?> get(@RequestParam Long id) {
        LlmProvider provider = llmProviderService.findById(id);
        if (provider == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }
        if (!SfcUIDValidator.validate(provider.getUid(), true)) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        return SfcJsonResult.getInstance(provider);
    }

    /**
     * 新增或修改提供商。
     * 新增时若未指定 uid 则默认为当前登录用户；公共（uid=0）配置仅允许管理员写入。
     * 修改时保留原归属 uid，防止越权篡改归属。
     *
     * @param provider 提供商实体
     * @return 保存后的提供商实体
     */
    @PostMapping("save")
    public SfcJsonResult<?> save(@RequestBody LlmProvider provider) {
        if (provider.getId() != null) {
            LlmProvider existing = llmProviderService.findById(provider.getId());
            if (existing == null) {
                throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
            }
            SfcUIDValidator.validateWithException(existing.getUid(), true);
            provider.setUid(existing.getUid());
        } else {
            if (provider.getUid() == null) {
                provider.setUid(SfcCurrentUserSupport.getCurrentUid());
            }
            if (provider.getUid() == null) {
                throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
            }
            SfcUIDValidator.validateWithException(provider.getUid(), true);
        }
        llmProviderService.save(provider);
        return SfcJsonResult.getInstance(provider);
    }

    /**
     * 删除提供商
     */
    @PostMapping("delete")
    public SfcJsonResult<?> delete(@RequestParam Long id) {
        LlmProvider provider = llmProviderService.findById(id);
        if (provider != null) {
            SfcUIDValidator.validateWithException(provider.getUid(), true);
            llmProviderService.delete(id);
        }
        return SfcJsonResult.emptySuccess();
    }
}
