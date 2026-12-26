package com.sfc.ai.core.tool;

import com.sfc.ai.tool.CommonTools;
import com.sfc.ai.tool.Base64SaveTools;
import com.sfc.ai.tool.Base64Tools;
import com.sfc.ai.tool.HttpFetchTools;
import com.sfc.ai.tool.NetDiskTools;
import com.sfc.ai.tool.NetdiskImageTools;
import com.sfc.ai.tool.TextSearchTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.util.Arrays;
import java.util.List;

/**
 * 内建 AI 工具集门面。
 * <p>
 * 将 {@link CommonTools}、{@link NetDiskTools}、{@link TextSearchTools}、{@link HttpFetchTools}、
 * {@link Base64Tools}、{@link Base64SaveTools} 六个 Spring Bean 聚合为统一的基础 {@link ToolCallback} 列表，
 * 并把仅图片能力模型可用的 {@link NetdiskImageTools} 单独暴露给 {@code ChatRunner} 按能力追加。
 */
public class ToolProvider {

    private final List<ToolCallback> toolCallbacks;

    /** 仅图片能力模型可用的读图工具回调。 */
    private final List<ToolCallback> imageReadToolCallbacks;

    /**
     * 构造内建工具集门面并扫描敏感工具注解。
     *
     * @param commonTools         通用工具
     * @param netDiskTools        网盘工具
     * @param textSearchTools     全文搜索工具
     * @param httpFetchTools      HTTP 抓取工具
     * @param base64Tools         Base64 直接转换工具
     * @param base64SaveTools     Base64 编码存盘工具
     * @param netdiskImageTools   网盘图片读取工具
     * @param sensitiveToolRegistry 敏感工具注册表
     */
    public ToolProvider(CommonTools commonTools,
                        NetDiskTools netDiskTools,
                        TextSearchTools textSearchTools,
                        HttpFetchTools httpFetchTools,
                        Base64Tools base64Tools,
                        Base64SaveTools base64SaveTools,
                        NetdiskImageTools netdiskImageTools,
                        SensitiveToolRegistry sensitiveToolRegistry) {
        this.toolCallbacks = Arrays.asList(ToolCallbacks.from(commonTools, netDiskTools, textSearchTools,
                httpFetchTools, base64Tools, base64SaveTools));
        this.imageReadToolCallbacks = Arrays.asList(ToolCallbacks.from(netdiskImageTools));
        // 扫描所有内建工具 Bean，注册 @SensitiveTool 注解
        sensitiveToolRegistry.scanBean(commonTools);
        sensitiveToolRegistry.scanBean(netDiskTools);
        sensitiveToolRegistry.scanBean(textSearchTools);
        sensitiveToolRegistry.scanBean(httpFetchTools);
        sensitiveToolRegistry.scanBean(base64Tools);
        sensitiveToolRegistry.scanBean(base64SaveTools);
    }

    /**
     * 获取所有内建工具回调列表。
     */
    public List<ToolCallback> allToolCallbacks() {
        return toolCallbacks;
    }

    /**
     * 获取仅对具备图片能力模型开放的读图工具回调。
     *
     * @return 读图工具回调列表
     */
    public List<ToolCallback> imageReadToolCallbacks() {
        return imageReadToolCallbacks;
    }
}
