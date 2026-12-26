package com.sfc.ai.core.net;

import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 服务端出站 HTTP 请求的共享客户端与响应读取限制。
 */
public final class OutboundHttpSupport {

    /**
     * 单个上游 JSON 响应的最大字节数
     */
    public static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    /**
     * 工具类不允许实例化。
     */
    private OutboundHttpSupport() {
    }

    /**
     * 创建禁用重定向、带统一超时与禁止自动重试的 OkHttp 客户端。
     *
     * @param dns 自定义 DNS 解析器；为空时使用系统 DNS
     * @return 新的客户端实例
     */
    public static OkHttpClient createClient(Dns dns) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false);
        if (dns != null) {
            builder.dns(dns);
        }
        return builder.build();
    }

    /**
     * 以有界方式读取 UTF-8 响应体，超过大小限制即中止。
     *
     * @param body     响应体
     * @param maxBytes 允许的最大字节数
     * @return 响应体文本
     * @throws IOException 响应体为空、读取失败或超过大小限制时抛出
     */
    public static String readLimitedBody(ResponseBody body, int maxBytes) throws IOException {
        if (body == null) {
            throw new IOException("上游响应体为空");
        }
        if (body.contentLength() > maxBytes) {
            throw new IOException("上游响应体超过大小限制");
        }
        try (InputStream inputStream = body.byteStream()) {
            byte[] bytes = inputStream.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IOException("上游响应体超过大小限制");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
}
