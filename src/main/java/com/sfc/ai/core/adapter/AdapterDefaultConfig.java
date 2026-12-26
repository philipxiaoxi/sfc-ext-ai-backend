package com.sfc.ai.core.adapter;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * LLM 适配器的默认配置对象。
 * <p>
 * 当前仅包含默认请求地址，后续可按适配器扩展更多默认项。
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AdapterDefaultConfig {

    /**
     * 适配器默认请求地址
     */
    private String baseUrl;
}
