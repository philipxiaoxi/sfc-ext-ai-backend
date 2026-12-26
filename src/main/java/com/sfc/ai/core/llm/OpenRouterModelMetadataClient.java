package com.sfc.ai.core.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.sfc.ai.config.AiLlmProperties;
import com.sfc.ai.core.net.OutboundHttpSupport;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 拉取并解析 OpenRouter 提供的模型元数据。
 */
@RequiredArgsConstructor
public class OpenRouterModelMetadataClient {

    /**
     * LLM 相关配置属性
     */
    private final AiLlmProperties properties;

    /**
     * 固定访问服务端配置的 OpenRouter 地址，不携带用户凭据
     */
    private final OkHttpClient client = OutboundHttpSupport.createClient(null);

    /**
     * 拉取 OpenRouter 模型元数据列表。
     *
     * @return 归一化后的模型元数据列表，保证非空
     * @throws IOException 请求失败、响应超限或结构无效时抛出
     */
    public List<OpenRouterModelMetadata> fetchModels() throws IOException {
        HttpUrl url = HttpUrl.parse(properties.getOpenRouterModelsUrl() == null
                ? ""
                : properties.getOpenRouterModelsUrl().trim());
        if (url == null) {
            throw new IOException("OpenRouter 模型列表地址配置无效");
        }
        Request request = new Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("OpenRouter 返回 HTTP " + response.code());
            }
            ResponseBody body = response.body();
            String responseText = OutboundHttpSupport.readLimitedBody(body, OutboundHttpSupport.MAX_RESPONSE_BYTES);
            return parseModels(responseText);
        }
    }

    /**
     * 解析 OpenRouter 响应中的模型 ID、上下文长度与输入模态。
     *
     * @param responseText 响应文本
     * @return 归一化后的模型元数据列表
     * @throws IOException JSON 无效或没有有效模型条目时抛出
     */
    private List<OpenRouterModelMetadata> parseModels(String responseText) throws IOException {
        JsonNode root;
        try {
            root = SfcMapperHolder.mapper.readTree(responseText);
        } catch (Exception e) {
            throw new IOException("OpenRouter 响应 JSON 无法解析", e);
        }
        JsonNode data = root == null ? null : root.get("data");
        if (data == null || !data.isArray() || data.isEmpty()) {
            throw new IOException("OpenRouter 响应缺少有效的 data 数组");
        }
        List<OpenRouterModelMetadata> models = new ArrayList<>();
        for (JsonNode node : data) {
            if (node == null || !node.isObject()) {
                continue;
            }
            JsonNode idNode = node.get("id");
            if (idNode == null || !idNode.isTextual() || !SfcStringUtils.hasText(idNode.asText())) {
                continue;
            }
            String id = idNode.asText().trim();
            Integer contextLength = parseContextLength(node.get("context_length"));
            List<String> inputModalities = parseInputModalities(node);
            models.add(new OpenRouterModelMetadata(id, contextLength, inputModalities));
        }
        if (models.isEmpty()) {
            throw new IOException("OpenRouter 响应中没有有效的模型条目");
        }
        return models;
    }

    /**
     * 解析正整数上下文长度。
     *
     * @param node context_length 节点
     * @return 正整数上下文长度；未知或超出 Integer 范围时返回 null
     */
    private static Integer parseContextLength(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        int value = node.asInt();
        return value > 0 ? value : null;
    }

    /**
     * 解析 architecture.input_modalities 数组并保留未知字符串。
     *
     * @param modelNode 单个模型节点
     * @return 输入模态列表
     */
    private static List<String> parseInputModalities(JsonNode modelNode) {
        JsonNode architecture = modelNode.get("architecture");
        JsonNode modalitiesNode = architecture == null ? null : architecture.get("input_modalities");
        if (modalitiesNode == null || !modalitiesNode.isArray()) {
            return new ArrayList<>();
        }
        Set<String> modalities = new LinkedHashSet<>();
        for (JsonNode modalityNode : modalitiesNode) {
            if (modalityNode != null && modalityNode.isTextual() && SfcStringUtils.hasText(modalityNode.asText())) {
                modalities.add(modalityNode.asText().trim());
            }
        }
        return new ArrayList<>(modalities);
    }
}
