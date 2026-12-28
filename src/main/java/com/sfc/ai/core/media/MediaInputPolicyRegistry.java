package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.common.exception.SfcJsonException;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 媒体输入策略注册表。
 */
public class MediaInputPolicyRegistry {

    /** 按模态索引的策略表。 */
    private final Map<MediaModality, MediaInputPolicy> policies;

    /**
     * 构造策略注册表。
     *
     * @param policyList 容器中的全部媒体输入策略
     */
    public MediaInputPolicyRegistry(List<MediaInputPolicy> policyList) {
        EnumMap<MediaModality, MediaInputPolicy> map = new EnumMap<>(MediaModality.class);
        if (policyList != null) {
            for (MediaInputPolicy policy : policyList) {
                if (policy != null && policy.modality() != null) {
                    map.put(policy.modality(), policy);
                }
            }
        }
        this.policies = Collections.unmodifiableMap(map);
    }

    /**
     * 按模态获取策略。
     *
     * @param modality 媒体模态
     * @return 对应策略；本期未开放时返回 null
     */
    public MediaInputPolicy find(MediaModality modality) {
        return policies.get(modality);
    }

    /**
     * 按协议字符串解析并获取已启用的策略。
     *
     * @param modalityValue 协议中的模态字符串
     * @return 媒体输入策略
     * @throws SfcJsonException 模态暂不支持时抛出
     */
    public MediaInputPolicy require(String modalityValue) {
        MediaInputPolicy policy = policies.get(MediaModality.fromValue(modalityValue));
        if (policy == null) {
            throw new SfcJsonException(400, "暂不支持该附件类型: " + modalityValue);
        }
        return policy;
    }

    /**
     * 按模态获取已启用的策略。
     *
     * @param modality 媒体模态
     * @return 媒体输入策略
     * @throws SfcJsonException 模态暂不支持时抛出
     */
    public MediaInputPolicy require(MediaModality modality) {
        MediaInputPolicy policy = find(modality);
        if (policy == null) {
            throw new SfcJsonException(400, "暂不支持该附件类型: " + modality.getValue());
        }
        return policy;
    }
}
