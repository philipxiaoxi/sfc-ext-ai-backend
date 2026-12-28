package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import com.sfc.common.exception.SfcJsonException;

import java.util.EnumMap;
import java.util.Map;

/**
 * 单个用户轮次的媒体附件限额计数器。
 *
 * <p>显式附图与 AI 工具读图共享同一个预算实例；每种模态独立按对应策略计数。</p>
 */
public final class MediaTurnBudget {

    /** 媒体输入策略注册表。 */
    private final MediaInputPolicyRegistry policyRegistry;

    /** 每个模态已经使用的数量与字节数。 */
    private final Map<MediaModality, Usage> usages = new EnumMap<>(MediaModality.class);

    /**
     * 构造单轮预算。
     *
     * @param policyRegistry 媒体输入策略注册表
     */
    public MediaTurnBudget(MediaInputPolicyRegistry policyRegistry) {
        this.policyRegistry = policyRegistry;
    }

    /**
     * 校验即将新增的附件不会超过数量、单文件与合计大小限制；不改变当前计数。
     *
     * @param modality 媒体模态
     * @param size     附件原始字节数
     * @throws SfcJsonException 超过任一限制时抛出
     */
    public synchronized void assertCanReserve(MediaModality modality, long size) {
        MediaInputPolicy policy = policyRegistry.require(modality);
        Usage usage = usages.getOrDefault(modality, Usage.EMPTY);
        String name = modality.getDisplayName();
        if (size < 0) {
            throw new SfcJsonException(400, name + "大小不能为负数");
        }
        if (size > policy.maxSingleBytes()) {
            throw new SfcJsonException(413, "单个" + name + "大小为 " + formatBytes(size)
                    + "，超过上限 " + formatBytes(policy.maxSingleBytes()));
        }
        if (usage.count() + 1 > policy.maxPerTurn()) {
            throw new SfcJsonException(400, "本轮最多可输入 " + policy.maxPerTurn() + " 个" + name);
        }
        if (usage.bytes() + size > policy.maxTotalBytes()) {
            throw new SfcJsonException(413, "本轮" + name + "合计大小超过上限 "
                    + formatBytes(policy.maxTotalBytes()));
        }
    }

    /**
     * 校验并占用一次附件额度。
     *
     * @param modality 媒体模态
     * @param size     附件原始字节数
     * @throws SfcJsonException 超过任一限制时抛出
     */
    public synchronized void reserve(MediaModality modality, long size) {
        assertCanReserve(modality, size);
        Usage usage = usages.getOrDefault(modality, Usage.EMPTY);
        usages.put(modality, new Usage(usage.count() + 1, usage.bytes() + size));
    }

    /**
     * 将字节数格式化为便于提示的容量文本。
     *
     * @param bytes 字节数
     * @return 容量文本
     */
    private static String formatBytes(long bytes) {
        long mib = 1024L * 1024L;
        if (bytes >= mib && bytes % mib == 0) {
            return (bytes / mib) + " MiB";
        }
        return bytes + " 字节";
    }

    /**
     * 某模态当前已使用的数量与字节数。
     *
     * @param count 数量
     * @param bytes 合计字节数
     */
    private record Usage(int count, long bytes) {
        /** 尚未使用任何额度。 */
        private static final Usage EMPTY = new Usage(0, 0);
    }
}
