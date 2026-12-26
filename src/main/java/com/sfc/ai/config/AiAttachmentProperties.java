package com.sfc.ai.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 对话直接发送给模型的附件配置。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "sfc.ai.attachment")
public class AiAttachmentProperties {

    /** 默认的 AI 对话附件存储域标识。 */
    public static final String DEFAULT_STORAGE_DOMAIN = "ai_chat";

    /** 所有 AI 对话附件使用的 core AttachStorage 存储域。 */
    private String storageDomain = DEFAULT_STORAGE_DOMAIN;

    /** 图片模态的单轮输入限制。 */
    private ImageLimits image = new ImageLimits();

    /**
     * 图片模态的单轮输入限制。
     */
    @Getter
    @Setter
    public static class ImageLimits {

        /** 每个用户轮次最多新增的图片数量（显式附图与工具读图合计）。 */
        private int maxPerTurn = 4;

        /** 单张图片允许的最大原始字节数。 */
        private long maxSingleBytes = 10L * 1024 * 1024;

        /** 每个用户轮次新增图片允许的合计原始字节数。 */
        private long maxTotalBytes = 20L * 1024 * 1024;
    }
}
