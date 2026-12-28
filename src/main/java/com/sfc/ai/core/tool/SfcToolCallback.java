package com.sfc.ai.core.tool;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.Objects;

/**
 * 携带 {@link SfcToolMetadata} 的咸鱼云统一工具回调装饰器。
 * <p>
 * 包装底层 Spring AI {@link ToolCallback}，在不改变工具定义与调用语义的前提下，
 * 通过 {@link #getToolMetadata()} 暴露统一的敏感操作、媒体拆包与模态能力元信息。
 */
public final class SfcToolCallback implements ToolCallback {

    /** 被包装的底层工具回调。 */
    private final ToolCallback delegate;

    /** 咸鱼云统一工具元数据。 */
    private final SfcToolMetadata metadata;

    /**
     * 构造咸鱼云统一工具回调装饰器。
     *
     * @param delegate 底层工具回调，不可为 null
     * @param metadata 统一工具元数据，不可为 null
     */
    public SfcToolCallback(@NonNull ToolCallback delegate, @NonNull SfcToolMetadata metadata) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        this.metadata = Objects.requireNonNull(metadata, "metadata 不能为空");
    }

    /**
     * 获取被包装的底层工具回调。
     *
     * @return 底层工具回调
     */
    public @NonNull ToolCallback getDelegate() {
        return delegate;
    }

    @Override
    public @NonNull ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public @NonNull SfcToolMetadata getToolMetadata() {
        return metadata;
    }

    @Override
    public @NonNull String call(@NonNull String toolInput) {
        return delegate.call(toolInput);
    }

    @Override
    public @NonNull String call(@NonNull String toolInput, @Nullable ToolContext toolContext) {
        return delegate.call(toolInput, toolContext);
    }
}
