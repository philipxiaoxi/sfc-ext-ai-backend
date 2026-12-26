package com.sfc.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 服务 Base64 工具配置属性。
 */
@Data
@ConfigurationProperties(prefix = "sfc.ai.base64")
public class AiBase64Properties {

    /**
     * 独立转码工具直接返回 Base64 正文时允许的最大源字节数。
     *
     * <p>文本按 UTF-8 编码后的字节数计算，网盘文件按实际读取字节数计算；存盘工具不受该上限约束。</p>
     */
    private long maxSourceBytes = 8192L;
}
