package com.sfc.ai.core.net;

import com.sfc.ai.config.AiHttpProperties;
import com.sfc.common.exception.SfcJsonException;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * HTTP 抓取工具的安全传输层。
 *
 * <p>负责 URL/方法/请求头校验、SSRF 地址校验与 DNS 绑定、逐跳重定向跟随以及总超时控制。
 * 业务层的文本结果解析、网盘上传源与存盘逻辑由 {@code HttpFetchTools} 完成。</p>
 */
public class HttpFetchClient {

    /** 允许的 HTTP 请求方法 */
    private static final Set<String> ALLOWED_METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    /** 在 OkHttp 中必须携带请求体的方法（无调用方请求体时补一个空请求体） */
    private static final Set<String> METHODS_REQUIRING_BODY = Set.of("POST", "PUT", "PATCH");

    /** 由工具管理的协议控制头（大小写不敏感），不允许调用方自定义 */
    private static final Set<String> BLOCKED_HEADERS = Set.of(
            "host",
            "content-length",
            "connection",
            "transfer-encoding",
            "upgrade",
            "expect",
            "te",
            "trailer",
            "keep-alive",
            "proxy-connection",
            "proxy-authorization",
            "accept-encoding"
    );

    /** 跨源重定向时需要移除的敏感请求头（小写） */
    private static final Set<String> CROSS_ORIGIN_STRIPPED_HEADERS =
            Set.of("authorization", "proxy-authorization", "cookie", "cookie2");

    /** 需要跟随的 HTTP 重定向状态码 */
    private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);

    /** 最大重定向跳数 */
    private static final int MAX_REDIRECTS = 5;

    /** 空请求体：用于 OkHttp 要求 POST/PUT/PATCH 必须有 body 的场景 */
    private static final RequestBody EMPTY_REQUEST_BODY = RequestBody.create(new byte[0]);

    /** 合法 HTTP 请求头名称的字符模式 */
    private static final Pattern HEADER_NAME_PATTERN =
            Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    /** HTTP 工具配置 */
    private final AiHttpProperties properties;

    /** 共享连接池的基础客户端；每次请求按目标地址重新绑定 DNS 与超时 */
    private final OkHttpClient baseClient;

    /**
     * 构造安全 HTTP 传输客户端。
     *
     * @param properties HTTP 抓取工具配置
     */
    public HttpFetchClient(AiHttpProperties properties) {
        this.properties = properties;
        this.baseClient = new OkHttpClient.Builder()
                .connectTimeout(toPositiveMillis(properties.getConnectTimeout()), TimeUnit.MILLISECONDS)
                .readTimeout(toPositiveMillis(properties.getIdleTimeout()), TimeUnit.MILLISECONDS)
                .writeTimeout(toPositiveMillis(properties.getIdleTimeout()), TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .proxy(Proxy.NO_PROXY)
                .build();
    }

    /**
     * 发起一次 HTTP 请求；无请求体时自动跟随重定向，带请求体时不跟随。
     *
     * <p>调用方负责关闭返回的 {@link Response}。返回响应前，每一跳都会校验目标协议与地址；
     * 重定向会按 HTTP 语义改写方法和请求头，并在跨源时剥离凭据头。</p>
     *
     * @param rawUrl      原始请求 URL，仅支持 http/https
     * @param method      请求方法；为 null 或空白时使用 GET
     * @param headers     自定义请求头，可为 null
     * @param body        调用方请求体，可为 null；GET/HEAD 不允许携带
     * @param hasUserBody 调用方是否显式提供了请求体（包括空的原始 body 或 multipart）
     * @param timeout     单次调用的总超时
     * @return OkHttp 最终响应（调用方负责关闭）
     */
    public Response execute(String rawUrl, String method, Map<String, String> headers,
                            RequestBody body, boolean hasUserBody, Duration timeout) {
        String normalizedMethod = normalizeMethod(method);
        if (hasUserBody && ("GET".equals(normalizedMethod) || "HEAD".equals(normalizedMethod))) {
            throw new SfcJsonException(400, normalizedMethod + " 请求不能携带请求体");
        }
        Map<String, String> safeHeaders = sanitizeHeaders(headers);
        HttpUrl startUrl = parseUrl(rawUrl);
        long timeoutMillis = toPositiveMillis(timeout);
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        return executeWithRedirects(startUrl, normalizedMethod, safeHeaders, body, hasUserBody,
                deadlineNanos, timeoutMillis);
    }

    /**
     * 执行请求并处理重定向循环。
     *
     * @param startUrl     起始 URL
     * @param method       请求方法
     * @param headers      已校验的请求头
     * @param body         调用方请求体
     * @param hasUserBody  调用方是否显式提供了请求体
     * @param deadlineNanos 总截止时间（System.nanoTime 口径）
     * @param timeoutMillis 原始总超时毫秒数，用于错误提示
     * @return 最终响应
     */
    private Response executeWithRedirects(HttpUrl startUrl, String method, Map<String, String> headers,
                                          RequestBody body, boolean hasUserBody,
                                          long deadlineNanos, long timeoutMillis) {
        HttpUrl currentUrl = startUrl;
        String currentMethod = method;
        Map<String, String> currentHeaders = new LinkedHashMap<>(headers);
        RequestBody currentBody = body;
        int redirectCount = 0;

        while (true) {
            long remaining = remainingMillis(deadlineNanos);
            if (remaining <= 0) {
                throw timeoutException(timeoutMillis);
            }
            Response response = executeOne(currentUrl, currentMethod, currentHeaders, currentBody, remaining);
            int code = response.code();
            String location = response.header("Location");
            boolean redirect = REDIRECT_STATUSES.contains(code) && location != null;
            if (!hasUserBody && redirect) {
                if (redirectCount >= MAX_REDIRECTS) {
                    response.close();
                    throw new SfcJsonException(400, "HTTP 重定向次数超过上限（最多 " + MAX_REDIRECTS + " 次）");
                }
                response.close();
                HttpUrl nextUrl = resolveRedirect(currentUrl, location);
                boolean crossOrigin = !sameOrigin(currentUrl, nextUrl);
                if (crossOrigin) {
                    stripSensitiveHeaders(currentHeaders);
                }
                if (code == 303) {
                    if (!"HEAD".equals(currentMethod)) {
                        currentMethod = "GET";
                        currentBody = null;
                        removeBodyHeaders(currentHeaders);
                    }
                } else if ((code == 301 || code == 302) && "POST".equals(currentMethod)) {
                    currentMethod = "GET";
                    currentBody = null;
                    removeBodyHeaders(currentHeaders);
                }
                currentUrl = nextUrl;
                redirectCount++;
                continue;
            }
            return response;
        }
    }

    /**
     * 执行单跳请求，使用已解析并校验过的目标地址绑定 DNS。
     *
     * @param url           当前目标 URL
     * @param method        当前请求方法
     * @param headers       当前请求头
     * @param body          当前请求体，可为 null
     * @param remainingMillis 当前跳剩余的总超时毫秒数
     * @return 当前跳响应
     */
    private Response executeOne(HttpUrl url, String method, Map<String, String> headers,
                                RequestBody body, long remainingMillis) {
        List<InetAddress> addresses = resolveAndValidate(url);
        String expectedHost = url.host();
        Dns pinnedDns = hostname -> {
            if (!expectedHost.equalsIgnoreCase(hostname)) {
                throw new UnknownHostException(hostname);
            }
            return addresses;
        };
        OkHttpClient client = baseClient.newBuilder()
                .dns(pinnedDns)
                .callTimeout(remainingMillis, TimeUnit.MILLISECONDS)
                .build();
        Request.Builder builder = new Request.Builder().url(url);
        for (Map.Entry<String, String> header : headers.entrySet()) {
            builder.addHeader(header.getKey(), header.getValue());
        }
        RequestBody wireBody = body;
        if (wireBody == null && METHODS_REQUIRING_BODY.contains(method)) {
            wireBody = EMPTY_REQUEST_BODY;
        }
        builder.method(method, wireBody);
        try {
            return client.newCall(builder.build()).execute();
        } catch (IOException e) {
            String message = messageOf(e);
            if (e instanceof InterruptedIOException) {
                throw new SfcJsonException(504, "HTTP 请求超时、被取消或被中断: " + message);
            }
            throw new SfcJsonException(502, "HTTP 请求失败: " + message);
        }
    }

    /**
     * 解析目标主机并校验所有地址是否在允许的网段内。
     *
     * @param url 目标 URL
     * @return 本次要绑定的地址列表
     */
    private List<InetAddress> resolveAndValidate(HttpUrl url) {
        InetAddress[] addresses;
        try {
            addresses = OutboundNetworkGuard.resolveAllAddresses(url.host());
        } catch (UnknownHostException e) {
            throw new SfcJsonException(400, "无法解析目标主机: " + url.host());
        }
        if (!properties.isAllowPrivateNetwork() && OutboundNetworkGuard.hasDisallowedAddress(addresses)) {
            throw new SfcJsonException(403,
                    "目标主机解析到私网、环回、链路本地等受限地址，已拒绝访问: " + url.host());
        }
        return List.of(addresses);
    }

    /**
     * 校验并解析请求 URL。
     *
     * @param rawUrl 原始 URL
     * @return HttpUrl 实例
     */
    private HttpUrl parseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new SfcJsonException(400, "请求 URL 不能为空");
        }
        HttpUrl url = HttpUrl.parse(rawUrl.trim());
        if (url == null || (!"http".equals(url.scheme()) && !"https".equals(url.scheme()))) {
            throw new SfcJsonException(400, "无效的请求 URL，仅支持 http/https: " + rawUrl);
        }
        return url;
    }

    /**
     * 规范化并校验请求方法。
     *
     * @param method 原始请求方法，可为 null
     * @return 大写后的方法名
     */
    private String normalizeMethod(String method) {
        if (method == null || method.isBlank()) {
            return "GET";
        }
        String normalized = method.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(normalized)) {
            throw new SfcJsonException(400, "不支持的 HTTP 请求方法: " + method
                    + "（仅支持 GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS）");
        }
        return normalized;
    }

    /**
     * 校验并复制自定义请求头，拒绝协议控制头与非法名称/值。
     *
     * @param headers 原始请求头，可为 null
     * @return 可修改的请求头副本（保留插入顺序）
     */
    private Map<String, String> sanitizeHeaders(Map<String, String> headers) {
        Map<String, String> result = new LinkedHashMap<>();
        if (headers == null) {
            return result;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null || name.isBlank()) {
                throw new SfcJsonException(400, "请求头名称不能为空");
            }
            if (!HEADER_NAME_PATTERN.matcher(name).matches()) {
                throw new SfcJsonException(400, "非法请求头名称: " + name);
            }
            if (BLOCKED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw new SfcJsonException(400, "不允许自定义协议控制头: " + name
                        + "（由工具自动管理）");
            }
            if (value == null) {
                throw new SfcJsonException(400, "请求头 " + name + " 的值不能为空");
            }
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                throw new SfcJsonException(400, "请求头 " + name + " 的值不能包含换行符");
            }
            result.put(name, value);
        }
        return result;
    }

    /**
     * 解析重定向的 Location 目标地址。
     *
     * @param current  当前 URL
     * @param location Location 请求头值
     * @return 下一跳 URL
     */
    private HttpUrl resolveRedirect(HttpUrl current, String location) {
        if (location == null || location.isBlank()) {
            throw new SfcJsonException(400, "重定向响应缺少有效的 Location");
        }
        HttpUrl next;
        try {
            next = current.resolve(location.trim());
        } catch (RuntimeException e) {
            next = null;
        }
        if (next == null) {
            throw new SfcJsonException(400, "无效的重定向地址: " + location);
        }
        return next;
    }

    /**
     * 判断两个 URL 是否同源（协议、主机、端口一致）。
     *
     * @param left  左 URL
     * @param right 右 URL
     * @return 同源返回 true
     */
    private boolean sameOrigin(HttpUrl left, HttpUrl right) {
        return left.scheme().equalsIgnoreCase(right.scheme())
                && left.host().equalsIgnoreCase(right.host())
                && left.port() == right.port();
    }

    /**
     * 跨源重定向时删除请求头中的凭据字段。
     *
     * @param headers 请求头集合（原地修改）
     */
    private void stripSensitiveHeaders(Map<String, String> headers) {
        headers.keySet().removeIf(name -> CROSS_ORIGIN_STRIPPED_HEADERS.contains(name.toLowerCase(Locale.ROOT)));
    }

    /**
     * 方法改为 GET 后移除表示请求正文的请求头。
     *
     * @param headers 请求头集合（原地修改）
     */
    private void removeBodyHeaders(Map<String, String> headers) {
        headers.keySet().removeIf(name -> name.toLowerCase(Locale.ROOT).startsWith("content-"));
    }

    /**
     * 计算距离总截止时间的剩余毫秒数。
     *
     * @param deadlineNanos 截止时间（System.nanoTime 口径）
     * @return 剩余毫秒数；已过期返回 0
     */
    private long remainingMillis(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            return 0L;
        }
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining));
    }

    /**
     * 将时长换算为至少 1 毫秒的毫秒数。
     *
     * @param duration 时长；为 null 时按 1 毫秒处理
     * @return 毫秒数
     */
    private static long toPositiveMillis(Duration duration) {
        if (duration == null) {
            return 1L;
        }
        return Math.max(1L, duration.toMillis());
    }

    /**
     * 构造总超时异常。
     *
     * @param timeoutMillis 总超时毫秒数
     * @return 业务异常
     */
    private SfcJsonException timeoutException(long timeoutMillis) {
        return new SfcJsonException(504, "HTTP 请求超时（总超时 " + timeoutMillis + "ms）");
    }

    /**
     * 获取异常消息，空消息时回退为异常类名。
     *
     * @param throwable 异常
     * @return 非空消息文本
     */
    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }
}
