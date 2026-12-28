package com.sfc.ai.core.tool;

import com.sfc.ai.annotation.RequireMediaModality;
import com.sfc.ai.annotation.SensitiveTool;
import com.sfc.ai.annotation.SfcTool;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.model.media.MediaToolResult;
import com.sfc.common.utils.SfcStringUtils;
import lombok.Builder;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 咸鱼云统一工具元数据，实现并扩展 Spring AI 的 {@link ToolMetadata}。
 * <p>
 * 集中承载以下平台级工具元信息，并通过 {@link ToolCallback#getToolMetadata()} 原生透传至执行与调度层：
 * <ul>
 *   <li>Spring AI 原生元数据：{@link #returnDirect()} 与 {@link #requiresConfirmation()}</li>
 *   <li>敏感操作定义：{@link #sensitive}、{@link #purposeTemplate} 及模板渲染 {@link #resolvePurpose}</li>
 *   <li>媒体返回标记：{@link #returnsMediaResult}（是否需按 {@link MediaToolResult} 拆包附件）</li>
 *   <li>模型能力约束：{@link #requiredModalities}、{@link #matchAllModalities} 及可用性判定 {@link #isAvailable}</li>
 * </ul>
 */
@Getter
public final class SfcToolMetadata implements ToolMetadata {

    /** 默认的普通工具元数据实例（非敏感、非媒体返回、无模态限制）。 */
    public static final SfcToolMetadata DEFAULT = SfcToolMetadata.builder().build();

    /** 用途说明模板中的参数占位符模式：{paramName}。 */
    private static final Pattern PURPOSE_PLACEHOLDER_PATTERN = Pattern.compile("\\{(\\w+)}");

    /** 是否将工具结果直接返回调用方而不继续交给模型。 */
    private final boolean returnDirect;

    /** 是否需要用户确认（与 {@link #sensitive} 同步）。 */
    private final boolean requiresConfirmation;

    /** 是否为敏感操作（非完全授权模式下执行前需用户审批）。 */
    private final boolean sensitive;

    /** 敏感操作用途说明模板，支持 {@code {paramName}} 占位符；为空时回退为工具名称。 */
    private final @Nullable String purposeTemplate;

    /** 工具方法是否声明返回 {@link MediaToolResult}，用于执行层受控拆包媒体附件。 */
    private final boolean returnsMediaResult;

    /** 工具开放所需的模型媒体输入模态集合，为空表示无模态限制。 */
    private final List<MediaModality> requiredModalities;

    /** 多模态声明时的匹配语义：true 要求全部支持，false 支持任一即可。 */
    private final boolean matchAllModalities;

    @Builder
    private SfcToolMetadata(boolean returnDirect,
                            boolean requiresConfirmation,
                            boolean sensitive,
                            @Nullable String purposeTemplate,
                            boolean returnsMediaResult,
                            @Nullable List<MediaModality> requiredModalities,
                            @Nullable Boolean matchAllModalities) {
        this.returnDirect = returnDirect;
        this.sensitive = sensitive;
        this.requiresConfirmation = requiresConfirmation || sensitive;
        this.purposeTemplate = SfcStringUtils.hasText(purposeTemplate) ? purposeTemplate : null;
        this.returnsMediaResult = returnsMediaResult;
        this.requiredModalities = requiredModalities == null
                ? List.of()
                : requiredModalities.stream().filter(Objects::nonNull).distinct().toList();
        this.matchAllModalities = matchAllModalities == null || matchAllModalities;
    }

    @Override
    public boolean returnDirect() {
        return returnDirect;
    }

    @Override
    public boolean requiresConfirmation() {
        return requiresConfirmation;
    }

    /**
     * 判断当前工具在给定模型媒体输入能力下是否可用。
     *
     * @param modalitySupported 模态支持判断谓词，不可为 null
     * @return true 表示应对当前模型开放
     */
    public boolean isAvailable(Predicate<MediaModality> modalitySupported) {
        Objects.requireNonNull(modalitySupported, "modalitySupported 不能为空");
        if (requiredModalities.isEmpty()) {
            return true;
        }
        return matchAllModalities
                ? requiredModalities.stream().allMatch(modalitySupported)
                : requiredModalities.stream().anyMatch(modalitySupported);
    }

    /**
     * 渲染敏感操作用途说明：将 {@link #purposeTemplate} 中的 {@code {paramName}} 替换为实际参数值。
     * 未配置用途说明模板时回退为工具名称。
     *
     * @param toolName  工具名称
     * @param arguments 工具调用参数映射，可为 null
     * @return 渲染后的用途说明字符串
     */
    public String resolvePurpose(String toolName, @Nullable Map<String, Object> arguments) {
        if (!SfcStringUtils.hasText(purposeTemplate)) {
            return toolName;
        }
        Matcher matcher = PURPOSE_PLACEHOLDER_PATTERN.matcher(purposeTemplate);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String paramName = matcher.group(1);
            String value = arguments != null && arguments.containsKey(paramName)
                    ? String.valueOf(arguments.get(paramName))
                    : "?" + paramName;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 从 {@link ToolCallback} 中提取 {@link SfcToolMetadata}。
     * 若底层回调未携带 {@link SfcToolMetadata}（如 MCP 外部工具），则安全回退为 {@link #DEFAULT}。
     *
     * @param callback 工具回调，可为 null
     * @return 对应的 {@link SfcToolMetadata}，永不为 null
     */
    public static SfcToolMetadata from(@Nullable ToolCallback callback) {
        if (callback != null && callback.getToolMetadata() instanceof SfcToolMetadata sfcMetadata) {
            return sfcMetadata;
        }
        return DEFAULT;
    }

    /**
     * 根据 Spring AI 原生 {@link ToolMetadata}、工具方法签名与可选 {@link SfcTool} 注解构建统一元数据。
     *
     * @param baseMetadata Spring AI 原生工具元数据，可为 null
     * @param method       工具方法
     * @param sfcTool      方法上的 {@link SfcTool} 注解，未标注时为 null
     * @return 构建完成的 {@link SfcToolMetadata}
     */
    public static SfcToolMetadata fromMethod(@Nullable ToolMetadata baseMetadata,
                                             Method method,
                                             @Nullable SfcTool sfcTool) {
        boolean baseReturnDirect = baseMetadata != null && baseMetadata.returnDirect();
        boolean baseRequiresConfirmation = baseMetadata != null && baseMetadata.requiresConfirmation();
        boolean returnsMedia = MediaToolResult.class.isAssignableFrom(method.getReturnType());

        boolean isSensitive = false;
        String template = null;
        List<MediaModality> modalities = List.of();
        boolean matchAll = true;

        if (sfcTool != null) {
            SensitiveTool sensitiveConfig = sfcTool.sensitive();
            if (sensitiveConfig.enabled() || SfcStringUtils.hasText(sensitiveConfig.value())) {
                isSensitive = true;
                template = sensitiveConfig.value();
            }
            RequireMediaModality mediaConfig = sfcTool.media();
            if (mediaConfig.value().length > 0) {
                modalities = Arrays.asList(mediaConfig.value());
                matchAll = mediaConfig.matchAll();
            }
        }

        return SfcToolMetadata.builder()
                .returnDirect(baseReturnDirect)
                .requiresConfirmation(baseRequiresConfirmation)
                .sensitive(isSensitive)
                .purposeTemplate(template)
                .returnsMediaResult(returnsMedia)
                .requiredModalities(modalities)
                .matchAllModalities(matchAll)
                .build();
    }

    /**
     * 为客户端动态注册工具构建敏感配置元数据。
     *
     * @param sensitive       是否为敏感操作
     * @param purposeTemplate 用途说明模板，可为 null（为空时用途说明自动回退为工具名称）
     * @return 构建完成的 {@link SfcToolMetadata}
     */
    public static SfcToolMetadata forRegisteredTool(boolean sensitive, @Nullable String purposeTemplate) {
        if (!sensitive) {
            return DEFAULT;
        }
        return SfcToolMetadata.builder()
                .sensitive(true)
                .purposeTemplate(purposeTemplate)
                .build();
    }
}
