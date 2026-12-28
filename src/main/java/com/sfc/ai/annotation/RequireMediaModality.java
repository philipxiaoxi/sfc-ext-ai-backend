package com.sfc.ai.annotation;

import com.sfc.ai.constant.MediaModality;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明 AI 工具开放所需的模型媒体输入模态，作为 {@link SfcTool#media()} 的配置项使用。
 *
 * <p>{@code ToolProvider} 在按当前模型与适配器能力筛选可用工具时，仅在满足所声明的模态要求时
 * 才将对应工具暴露给模型；{@link #value()} 为空数组时表示无媒体模态限制。</p>
 */
@Target({})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireMediaModality {

    /**
     * 该工具所需的媒体输入模态集合；为空数组表示无限制。
     *
     * @return 所需媒体模态数组
     */
    MediaModality[] value() default {};

    /**
     * 声明多个模态时的匹配语义。
     * <ul>
     *   <li>{@code true}（默认）：模型与适配器必须同时支持 {@link #value()} 中的全部模态才开放该工具</li>
     *   <li>{@code false}：模型与适配器支持 {@link #value()} 中的任意一个模态即开放该工具</li>
     * </ul>
     *
     * @return 是否要求全部匹配
     */
    boolean matchAll() default true;
}
