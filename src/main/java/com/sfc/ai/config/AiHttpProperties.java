package com.sfc.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * AI 服务 HTTP 抓取工具的配置属性。
 */
@Data
@ConfigurationProperties(prefix = "sfc.ai.http")
public class AiHttpProperties {

    /**
     * 是否允许请求私网、环回、链路本地等受限地址；默认关闭，开启后对所有用户生效（管理员不豁免）。
     */
    private boolean allowPrivateNetwork = false;

    /**
     * 取文本模式允许返回的最大响应体字节数（解压后），默认 8 KiB。
     */
    private long textMaxBytes = 8192L;

    /**
     * 允许作为请求体上传的单个网盘源文件的最大字节数，默认 1 GiB。
     */
    private long uploadMaxBytes = 1024L * 1024 * 1024;

    /**
     * 存盘模式允许保存的最大响应体字节数，默认 1 GiB。
     */
    private long downloadMaxBytes = 1024L * 1024 * 1024;

    /**
     * 建立 TCP 连接的超时时间，默认 10 秒。
     */
    private Duration connectTimeout = Duration.ofSeconds(10);

    /**
     * 单次读写操作的空闲超时时间，默认 30 秒。
     */
    private Duration idleTimeout = Duration.ofSeconds(30);

    /**
     * 无文件上传的取文本请求总超时时间，默认 60 秒。
     */
    private Duration textTimeout = Duration.ofSeconds(60);

    /**
     * 包含网盘文件上传的请求总超时时间，默认 900 秒。
     */
    private Duration uploadTimeout = Duration.ofSeconds(900);

    /**
     * 存盘模式接收响应的总超时时间，默认 900 秒；同时带文件上传时总预算为 uploadTimeout + downloadTimeout。
     */
    private Duration downloadTimeout = Duration.ofSeconds(900);

    /**
     * 存盘模式临时文件目录；留空时使用 java.io.tmpdir。
     */
    private String tempDir = "";
}
