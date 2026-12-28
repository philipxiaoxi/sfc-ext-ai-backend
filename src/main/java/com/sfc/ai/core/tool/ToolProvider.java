package com.sfc.ai.core.tool;

import com.sfc.ai.annotation.SfcTool;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.tool.Base64SaveTools;
import com.sfc.ai.tool.Base64Tools;
import com.sfc.ai.tool.CommonTools;
import com.sfc.ai.tool.HttpFetchTools;
import com.sfc.ai.tool.NetDiskTools;
import com.sfc.ai.tool.NetdiskImageTools;
import com.sfc.ai.tool.TextSearchTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 内建 AI 工具集门面。
 * <p>
 * 统一聚合全部内建工具 Bean，并在初始化阶段通过单次扫描将每个 {@code @Tool} 方法的
 * {@link SfcTool} 注解与返回类型汇总为 {@link SfcToolMetadata}，包装为 {@link SfcToolCallback}，
 * 供执行层统一处理敏感校验与媒体拆包，并供调度层按模型媒体输入能力动态筛选可用工具。
 */
public class ToolProvider {

    /** 已注册的咸鱼云内建工具回调列表（均携带统一 {@link SfcToolMetadata}）。 */
    private final List<SfcToolCallback> toolCallbacks;

    /**
     * 构造内建工具集门面并统一扫描所有内建工具 Bean。
     *
     * @param commonTools       通用工具
     * @param netDiskTools      网盘工具
     * @param textSearchTools   全文搜索工具
     * @param httpFetchTools    HTTP 抓取工具
     * @param base64Tools       Base64 直接转换工具
     * @param base64SaveTools   Base64 编码存盘工具
     * @param netdiskImageTools 网盘图片读取工具
     */
    public ToolProvider(CommonTools commonTools,
                        NetDiskTools netDiskTools,
                        TextSearchTools textSearchTools,
                        HttpFetchTools httpFetchTools,
                        Base64Tools base64Tools,
                        Base64SaveTools base64SaveTools,
                        NetdiskImageTools netdiskImageTools) {
        List<Object> toolBeans = List.of(
                commonTools,
                netDiskTools,
                textSearchTools,
                httpFetchTools,
                base64Tools,
                base64SaveTools,
                netdiskImageTools
        );
        List<SfcToolCallback> callbacks = new ArrayList<>();
        for (Object bean : toolBeans) {
            callbacks.addAll(registerToolBean(bean));
        }
        this.toolCallbacks = Collections.unmodifiableList(callbacks);
    }

    /**
     * 按当前模型与适配器的媒体输入能力筛选可用的内建工具回调列表。
     * <p>
     * 未声明媒体模态约束的普通工具始终返回；已声明的工具仅在满足
     * {@link SfcToolMetadata#isAvailable(Predicate)} 条件时才包含在结果中。
     *
     * @param modalitySupported 模态支持判断谓词，不可为 null
     * @return 当前模型可用的内建工具回调列表
     */
    public List<ToolCallback> resolveToolCallbacks(Predicate<MediaModality> modalitySupported) {
        Objects.requireNonNull(modalitySupported, "modalitySupported 不能为空");
        return toolCallbacks
                .stream()
                .filter(callback -> callback.getToolMetadata().isAvailable(modalitySupported))
                .collect(Collectors.toList());
    }

    /**
     * 扫描单个工具 Bean 的 {@code @Tool} 与 {@link SfcTool} 元数据，并包装为 {@link SfcToolCallback}。
     *
     * @param toolBean 工具 Bean 实例
     * @return 该 Bean 下所有工具的统一回调列表
     */
    private static List<SfcToolCallback> registerToolBean(Object toolBean) {
        Map<String, Method> methodMap = scanToolMethods(toolBean);
        ToolCallback[] rawCallbacks = ToolCallbacks.from(toolBean);
        return Stream.of(rawCallbacks)
                .map(callback -> {
                    String toolName = callback.getToolDefinition().name();
                    Method method = methodMap.get(toolName);
                    SfcToolMetadata metadata;
                    if (method == null) {
                        metadata = SfcToolMetadata.DEFAULT;
                    } else {
                        metadata = SfcToolMetadata.fromMethod(
                                callback.getToolMetadata(),
                                method,
                                AnnotatedElementUtils.findMergedAnnotation(method, SfcTool.class));
                    }
                    return new SfcToolCallback(callback, metadata);
                })
                .toList();
    }

    /**
     * 反射扫描工具 Bean 上所有标注了 {@link Tool} 的方法，建立工具名称到方法对象的映射。
     *
     * @param toolBean 工具 Bean 实例
     * @return 工具名称到方法对象的映射
     */
    private static Map<String, Method> scanToolMethods(Object toolBean) {
        Class<?> targetClass = AopUtils.getTargetClass(toolBean);
        Map<String, Method> methodMap = new HashMap<>();
        for (Method method : ReflectionUtils.getUniqueDeclaredMethods(targetClass)) {
            Tool toolAnnotation = AnnotatedElementUtils.findMergedAnnotation(method, Tool.class);
            if (toolAnnotation == null) {
                continue;
            }
            String toolName = StringUtils.hasText(toolAnnotation.name())
                    ? toolAnnotation.name()
                    : method.getName();
            methodMap.put(toolName, method);
        }
        return methodMap;
    }
}
