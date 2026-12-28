package com.sfc.ai.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 敏感工具属性注解，作为 {@link SfcTool#sensitive()} 的配置项使用。
 * <p>
 * 当 {@link #enabled()} 为 {@code true} 或 {@link #value()} 非空白时，对应工具被视为敏感操作：
 * 在未开启“完全授权”模式时，执行前会先向客户端发送 {@code PERMISSION_REQUEST} 等待用户批准。
 */
@Target({})
@Retention(RetentionPolicy.RUNTIME)
public @interface SensitiveTool {

    /**
     * 用途说明模板，支持 {@code {paramName}} 占位符引用工具参数，
     * 例如：{@code "删除文件 {disk}:{path}/{name}"}。
     * <p>
     * 只要填写了非空白模板，即自动启用敏感校验，无需额外设置 {@link #enabled()}。
     *
     * @return 用途说明模板；默认空字符串表示未配置模板
     */
    String value() default "";

    /**
     * 显式开关。仅在希望标记为敏感操作且不自定义用途说明模板（回退为工具名称）时设为 {@code true}。
     *
     * @return 是否显式标记为敏感操作
     */
    boolean enabled() default false;
}
