package com.sfc.ai.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 咸鱼云 AI 工具扩展元数据注解。
 * <p>
 * 与 Spring AI 原生 {@code @Tool} 并列标注在工具方法上，用于统一声明敏感操作校验、
 * 模型媒体输入模态约束等平台级工具元数据；普通无特殊约束的工具仅需标注 {@code @Tool} 即可。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface SfcTool {

    /**
     * 敏感操作配置；默认不启用敏感校验。
     *
     * @return 敏感工具配置
     */
    SensitiveTool sensitive() default @SensitiveTool;

    /**
     * 所需模型媒体输入模态配置；默认无媒体模态限制。
     *
     * @return 媒体模态约束配置
     */
    RequireMediaModality media() default @RequireMediaModality;
}
