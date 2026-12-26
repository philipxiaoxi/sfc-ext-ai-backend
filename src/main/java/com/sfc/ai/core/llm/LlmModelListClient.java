package com.sfc.ai.core.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sfc.ai.model.param.LlmModelDiscoverParam;
import com.sfc.ai.core.net.OutboundHttpSupport;
import com.sfc.ai.core.net.OutboundNetworkGuard;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 请求 OpenAI 兼容的 /models 接口并解析提供商返回的模型 ID。
 */
@Slf4j
public class LlmModelListClient {

    /**
     * 不带内网校验的系统 DNS 基础客户端
     */
    private final OkHttpClient baseClient = OutboundHttpSupport.createClient(null);

    /**
     * 获取提供商返回的模型 ID 列表，并按首次出现顺序去除完全重复项。
     *
     * @param param               当前表单草稿的连接配置
     * @param bypassPrivateNetwork 是否豁免内网地址限制
     * @return 去重后的模型 ID 列表
     */
    public List<String> fetchModelIds(LlmModelDiscoverParam param, boolean bypassPrivateNetwork) {
        if (param == null) {
            throw new SfcJsonException(400, "模型发现参数不能为空");
        }
        String endpoint = resolveEndpoint(param);
        HttpUrl httpUrl = parseHttpUrl(endpoint);
        if (!bypassPrivateNetwork) {
            validatePublicHost(httpUrl.host());
        }
        Map<String, String> customHeaders = parseCustomHeaders(param.getCustomHeader());

        Request.Builder requestBuilder = new Request.Builder()
                .url(httpUrl)
                .get()
                .header("Accept", "application/json");
        String customAuthorization = null;
        try {
            for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                if ("Authorization".equalsIgnoreCase(entry.getKey())) {
                    if (SfcStringUtils.hasText(entry.getValue())) {
                        customAuthorization = entry.getValue();
                    }
                    continue;
                }
                requestBuilder.header(entry.getKey(), entry.getValue());
            }
            if (SfcStringUtils.hasText(customAuthorization)) {
                requestBuilder.header("Authorization", customAuthorization);
            } else if (SfcStringUtils.hasText(param.getApiKey())) {
                requestBuilder.header("Authorization", "Bearer " + param.getApiKey().trim());
            }
        } catch (IllegalArgumentException e) {
            throw new SfcJsonException(400, "自定义请求头格式无效: " + e.getMessage());
        }

        OkHttpClient client = bypassPrivateNetwork
                ? baseClient
                : baseClient.newBuilder().dns(createPublicOnlyDns()).build();
        try (Response response = client.newCall(requestBuilder.build()).execute()) {
            int status = response.code();
            if (status >= 300 && status < 400) {
                throw new SfcJsonException(502, "模型列表请求返回重定向，请直接填写最终模型列表地址");
            }
            if (!response.isSuccessful()) {
                log.warn("[LLM模型发现] 模型列表请求失败: host={}, status={}", httpUrl.host(), status);
                if (status == 401 || status == 403) {
                    throw new SfcJsonException(status, "模型列表接口鉴权失败（HTTP " + status + "），请检查 API 密钥或自定义请求头");
                }
                throw new SfcJsonException(502, "模型列表接口请求失败（HTTP " + status + "），请检查请求地址");
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new SfcJsonException(502, "模型列表接口返回了空响应");
            }
            String responseText;
            try {
                responseText = OutboundHttpSupport.readLimitedBody(body, OutboundHttpSupport.MAX_RESPONSE_BYTES);
            } catch (SocketTimeoutException e) {
                throw e;
            } catch (IOException e) {
                throw new SfcJsonException(502, "模型列表接口响应读取失败或超过大小限制");
            }
            return parseModelIds(responseText);
        } catch (SocketTimeoutException e) {
            throw new SfcJsonException(504, "获取模型列表超时，请检查请求地址或稍后重试");
        } catch (IOException e) {
            throw new SfcJsonException(502, "无法连接模型列表接口，请检查请求地址或网络连接");
        }
    }

    /**
     * 根据请求参数确定最终模型列表端点地址。
     *
     * @param param 模型发现参数
     * @return 完整端点地址
     */
    private String resolveEndpoint(LlmModelDiscoverParam param) {
        String modelListUrl = trimToEmpty(param.getModelListUrl());
        if (SfcStringUtils.hasText(modelListUrl)) {
            return modelListUrl;
        }
        String baseUrl = trimToEmpty(param.getBaseUrl());
        if (!SfcStringUtils.hasText(baseUrl)) {
            throw new SfcJsonException(400, "请求地址不能为空");
        }
        int queryIndex = baseUrl.indexOf('?');
        int fragmentIndex = baseUrl.indexOf('#');
        int suffixIndex = firstPositive(queryIndex, fragmentIndex);
        String prefix = suffixIndex >= 0 ? baseUrl.substring(0, suffixIndex) : baseUrl;
        String suffix = suffixIndex >= 0 ? baseUrl.substring(suffixIndex) : "";
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        if (!SfcStringUtils.hasText(prefix)) {
            throw new SfcJsonException(400, "请求地址不能为空");
        }
        return prefix + "/models" + suffix;
    }

    /**
     * 获取两个索引中第一个非负值。
     *
     * @param first  第一个索引
     * @param second 第二个索引
     * @return 第一个非负索引；均不存在时返回 -1
     */
    private static int firstPositive(int first, int second) {
        if (first < 0) {
            return second;
        }
        if (second < 0) {
            return first;
        }
        return Math.min(first, second);
    }

    /**
     * 校验并解析为 HTTP/HTTPS 的 OkHttp 地址。
     *
     * @param endpoint 原始端点
     * @return 解析后的地址
     */
    private static HttpUrl parseHttpUrl(String endpoint) {
        HttpUrl httpUrl;
        try {
            httpUrl = HttpUrl.parse(endpoint);
        } catch (IllegalArgumentException e) {
            httpUrl = null;
        }
        if (httpUrl == null) {
            throw new SfcJsonException(400, "无效的模型列表请求地址，仅支持 http 或 https 绝对地址");
        }
        if (SfcStringUtils.hasText(httpUrl.username()) || SfcStringUtils.hasText(httpUrl.password())) {
            throw new SfcJsonException(400, "模型列表请求地址不能包含用户信息");
        }
        return httpUrl;
    }

    /**
     * 校验主机解析出的全部 IP 均不是受限内网地址。
     *
     * @param host 目标主机
     */
    private static void validatePublicHost(String host) {
        InetAddress[] addresses;
        try {
            addresses = OutboundNetworkGuard.resolveAllAddresses(host);
        } catch (UnknownHostException e) {
            throw new SfcJsonException(400, "无法解析模型列表地址主机: " + host);
        }
        if (OutboundNetworkGuard.hasDisallowedAddress(addresses)) {
            throw new SfcJsonException(403, "系统已禁止普通用户访问本机或内网地址的 LLM 模型列表服务: " + host);
        }
    }

    /**
     * 创建只允许解析为公网地址的自定义 DNS。
     *
     * @return 自定义 DNS 解析器
     */
    private static Dns createPublicOnlyDns() {
        return hostname -> {
            InetAddress[] addresses = OutboundNetworkGuard.resolveAllAddresses(hostname);
            if (OutboundNetworkGuard.hasDisallowedAddress(addresses)) {
                throw new UnknownHostException("禁止连接本机或内网地址: " + hostname);
            }
            return Arrays.asList(addresses);
        };
    }

    /**
     * 解析 customHeader JSON 字符串，并校验请求头键值合法性。
     *
     * @param customHeader 自定义请求头 JSON 字符串
     * @return 自定义请求头映射
     */
    private static Map<String, String> parseCustomHeaders(String customHeader) {
        if (!SfcStringUtils.hasText(customHeader)) {
            return Map.of();
        }
        Map<String, Object> raw;
        try {
            raw = SfcMapperHolder.mapper.readValue(customHeader, new TypeReference<>() {
            });
        } catch (Exception e) {
            throw new SfcJsonException(400, "自定义请求头必须是合法的 JSON 对象");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (!SfcStringUtils.hasText(key) || key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0) {
                throw new SfcJsonException(400, "自定义请求头名称无效");
            }
            if (!(value instanceof String text)) {
                throw new SfcJsonException(400, "自定义请求头的值必须为字符串");
            }
            if (text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) {
                throw new SfcJsonException(400, "自定义请求头包含非法换行符");
            }
            headers.put(key.trim(), text);
        }
        return headers;
    }

    /**
     * 解析 OpenAI 兼容响应中的 data[].id，并按首次出现顺序去重。
     *
     * @param responseText 响应文本
     * @return 模型 ID 列表
     */
    private static List<String> parseModelIds(String responseText) {
        JsonNode root;
        try {
            root = SfcMapperHolder.mapper.readTree(responseText);
        } catch (Exception e) {
            throw new SfcJsonException(502, "模型列表接口返回格式无法解析，需为 OpenAI 兼容的 data[].id 结构");
        }
        JsonNode data = root == null ? null : root.get("data");
        if (data == null || !data.isArray()) {
            throw new SfcJsonException(502, "模型列表接口返回格式无法解析，需为 OpenAI 兼容的 data[].id 结构");
        }
        Set<String> modelIds = new LinkedHashSet<>();
        for (JsonNode node : data) {
            if (node == null || !node.isObject()) {
                continue;
            }
            JsonNode idNode = node.get("id");
            if (idNode != null && idNode.isTextual() && SfcStringUtils.hasText(idNode.asText())) {
                modelIds.add(idNode.asText().trim());
            }
        }
        return new ArrayList<>(modelIds);
    }

    /**
     * 将可空字符串清理为去首尾空白的字符串，空值转为空串。
     *
     * @param value 原始值
     * @return 清理后的字符串
     */
    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
