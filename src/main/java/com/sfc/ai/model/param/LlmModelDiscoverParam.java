package com.sfc.ai.model.param;

import lombok.Data;

/**
 * 获取 LLM 提供商模型列表的草稿请求参数。
 * <p>
 * 新增提供商尚未保存时也可直接使用当前表单中的连接配置发起模型发现请求。
 */
@Data
public class LlmModelDiscoverParam {

    /**
     * 提供商 API 请求地址
     */
    private String baseUrl;

    /**
     * API 密钥
     */
    private String apiKey;

    /**
     * 模型列表完整请求地址；为空时使用 baseUrl 拼接 /models
     */
    private String modelListUrl;

    /**
     * 自定义请求头，JSON 对象字符串
     */
    private String customHeader;
}
