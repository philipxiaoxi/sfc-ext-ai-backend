package com.sfc.ai.core.tool;

import com.sfc.ai.tool.CommonTools;
import com.sfc.ai.tool.HttpFetchTools;
import com.sfc.ai.tool.NetDiskTools;
import com.sfc.ai.tool.TextSearchTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.util.Arrays;
import java.util.List;

/**
 * 内建 AI 工具集门面。
 * <p>
 * 将 {@link CommonTools}、{@link NetDiskTools}、{@link TextSearchTools}、{@link HttpFetchTools}
 * 四个 Spring Bean 聚合为统一的 {@link ToolCallback} 列表，
 * 供 {@code ChatRunner} 注入使用。
 */
public class ToolProvider {

    private final List<ToolCallback> toolCallbacks;

    /**
     * 构造内建工具集门面并扫描敏感工具注解。
     *
     * @param commonTools         通用工具
     * @param netDiskTools        网盘工具
     * @param textSearchTools     全文搜索工具
     * @param httpFetchTools      HTTP 抓取工具
     * @param sensitiveToolRegistry 敏感工具注册表
     */
    public ToolProvider(CommonTools commonTools,
                        NetDiskTools netDiskTools,
                        TextSearchTools textSearchTools,
                        HttpFetchTools httpFetchTools,
                        SensitiveToolRegistry sensitiveToolRegistry) {
        this.toolCallbacks = Arrays.asList(ToolCallbacks.from(commonTools, netDiskTools, textSearchTools,
                httpFetchTools));
        // 扫描所有内建工具 Bean，注册 @SensitiveTool 注解
        sensitiveToolRegistry.scanBean(commonTools);
        sensitiveToolRegistry.scanBean(netDiskTools);
        sensitiveToolRegistry.scanBean(textSearchTools);
        sensitiveToolRegistry.scanBean(httpFetchTools);
    }

    /**
     * 获取所有内建工具回调列表。
     */
    public List<ToolCallback> allToolCallbacks() {
        return toolCallbacks;
    }
}
