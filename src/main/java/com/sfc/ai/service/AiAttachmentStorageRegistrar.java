package com.sfc.ai.service;

import com.sfc.ai.config.AiAttachmentProperties;
import com.sfc.cloud.remote.client.SfcCoreAttachStorageClient;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 服务拥有的附属存储（AttachStorage）存储域注册器。
 *
 * <p>存储域的 ID、名称和描述属于 AI 服务自身，通过 core 的通用外部注册接口进行幂等注册。
 * 应用启动时尽力注册；每次实际使用 AttachStorage 前也会确保已注册，失败时不缓存状态并允许后续调用重试。
 * 启动阶段的注册失败不会阻断 AI 服务启动。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class AiAttachmentStorageRegistrar implements ApplicationRunner {

    /** AI 对话附件存储域的显示名称。 */
    private static final String STORAGE_DOMAIN_NAME = "AI对话附件";

    /** AI 对话附件存储域的描述。 */
    private static final String STORAGE_DOMAIN_DESCRIPTION = "AI 对话中直接发送给模型的图片等附件";

    /** core 附属存储统一远程客户端。 */
    private final SfcCoreAttachStorageClient attachStorageClient;

    /** AI 附件配置，用于取得本服务拥有并需要注册的存储域标识。 */
    private final AiAttachmentProperties properties;

    /** 当前实例已成功向 core 注册并确认存在的存储域。 */
    private final Set<String> ensuredDomains = ConcurrentHashMap.newKeySet();

    /** 串行化同一实例的注册请求，避免并发首次使用时重复调用。 */
    private final Object registrationMonitor = new Object();

    /**
     * 应用启动后尽力注册当前配置的存储域；失败只记录告警，待实际使用时重试。
     *
     * @param args 应用启动参数
     */
    @Override
    public void run(@NonNull ApplicationArguments args) {
        try {
            ensureRegistered();
        } catch (RuntimeException e) {
            log.warn("启动阶段注册 AI 附件存储域失败，将在使用 AttachStorage 前重试：{}", e.getMessage(), e);
        }
    }

    /**
     * 确保 AI 附件配置指定的存储域已注册。
     */
    public void ensureRegistered() {
        ensureRegistered(properties.getStorageDomain());
    }

    /**
     * 确保指定存储域已注册为 AI 服务拥有的外部存储域。
     *
     * <p>成功结果按存储域 ID 缓存在当前实例；注册失败不会写入缓存，后续调用会再次尝试。
     * core 对相同 ID、名称和描述的重复注册是幂等的。</p>
     *
     * @param storageDomain 待确保的 AttachStorage 存储域标识
     */
    public void ensureRegistered(String storageDomain) {
        if (!SfcStringUtils.hasText(storageDomain)) {
            throw new SfcJsonException(400, "AI 附件存储域不能为空");
        }
        String normalizedDomain = storageDomain.trim();
        if (ensuredDomains.contains(normalizedDomain)) {
            return;
        }
        synchronized (registrationMonitor) {
            if (ensuredDomains.contains(normalizedDomain)) {
                return;
            }
            attachStorageClient.registerDomain(normalizedDomain, STORAGE_DOMAIN_NAME, STORAGE_DOMAIN_DESCRIPTION)
                    .getDataOrThrow();
            ensuredDomains.add(normalizedDomain);
            log.info("已确认 AI 附件 AttachStorage 存储域注册：{}", normalizedDomain);
        }
    }
}
