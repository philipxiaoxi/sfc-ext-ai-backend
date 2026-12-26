package com.sfc.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * AI 服务的 LLM 提供商相关配置属性。
 */
@Data
@ConfigurationProperties(prefix = "sfc.ai.llm")
public class AiLlmProperties {

    /**
     * 是否允许普通用户通过模型列表发现接口访问私网、环回或链路本地地址。
     * <p>
     * 管理员始终豁免该限制，默认关闭以防止 SSRF 风险。
     */
    private boolean allowPrivateNetwork = false;

    /**
     * OpenRouter 模型列表接口地址。
     */
    private String openRouterModelsUrl = "https://openrouter.ai/api/v1/models";

    /**
     * OpenRouter 模型元数据缓存有效期，默认 1 天。
     */
    private Duration openRouterCacheTtl = Duration.ofDays(1);
}
