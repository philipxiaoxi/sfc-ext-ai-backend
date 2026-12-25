package com.sfc.ai.core.mcp;

import com.sfc.ai.config.AiMcpProperties;
import com.sfc.ai.constant.McpTransportType;
import com.sfc.ai.model.param.McpServerSaveParam;
import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.ai.model.vo.McpServerDetailVo;
import com.sfc.ai.model.vo.McpTestResultVo;
import com.sfc.ai.model.vo.McpToolInfoVo;
import com.sfc.ai.service.AiMcpServerService;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.model.UserPrincipal;
import com.sfc.common.utils.SfcStringUtils;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.tool.ToolCallback;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * MCP 客户端生命周期与工具聚合管理器。
 * <p>
 * 负责：
 * <ul>
 *   <li>根据配置构建 Streamable HTTP / SSE / STDIO 传输层与 {@link McpSyncClient}</li>
 *   <li>按 MCP 服务 ID 维护连接池缓存（基于配置指纹自动失效、空闲 TTL 自动回收、停机优雅关闭）</li>
 *   <li>提供表单未落库参数的临时连接测试能力（握手 + 工具清单发现 + 即时释放）</li>
 *   <li>在对话请求时并发拉取当前用户已启用 MCP 的全部工具回调，为工具名添加符合 LLM 规范的安全前缀，
 *       并在单个 MCP 故障时降级跳过并产出告警提示</li>
 * </ul>
 */
@Slf4j
public class McpClientManager {

    /** LLM 工具名最大长度限制（兼容 OpenAI / DeepSeek 64 字符规范） */
    private static final int MAX_TOOL_NAME_LENGTH = 64;

    /** 分页拉取工具清单时的安全上限，防止异常服务端无限循环 */
    private static final int MAX_TOOL_LIST_PAGES = 20;

    /** 空闲清理扫描周期（秒） */
    private static final long CLEANUP_INTERVAL_SECONDS = 60;

    private final AiMcpServerService mcpServerService;
    private final McpSecurityValidator securityValidator;
    private final AiMcpProperties properties;

    /** 活跃 MCP 客户端缓存：key = mcpServerId */
    private final ConcurrentHashMap<Long, CachedMcpClient> clientCache = new ConcurrentHashMap<>();

    /** 按 mcpServerId 细粒度的初始化锁，避免并发请求重复拉起同一 MCP 连接/子进程 */
    private final ConcurrentHashMap<Long, Object> serverLocks = new ConcurrentHashMap<>();

    /** 并发解析多个 MCP 服务的虚拟线程执行器 */
    private final ExecutorService resolveExecutor = Executors.newVirtualThreadPerTaskExecutor();

    /** 空闲连接定时回收调度器 */
    private final ScheduledExecutorService cleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "sfc-mcp-idle-cleaner");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 构造 MCP 客户端管理器并启动空闲连接回收任务。
     *
     * @param mcpServerService  MCP 服务配置查询服务
     * @param securityValidator MCP 参数与网络安全校验器
     * @param properties        MCP 配置属性
     */
    public McpClientManager(AiMcpServerService mcpServerService,
                            McpSecurityValidator securityValidator,
                            AiMcpProperties properties) {
        this.mcpServerService = mcpServerService;
        this.securityValidator = securityValidator;
        this.properties = properties;
        this.cleanupScheduler.scheduleAtFixedRate(
                this::evictIdleClients,
                CLEANUP_INTERVAL_SECONDS,
                CLEANUP_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );
    }

    /**
     * 使用表单参数临时建立 MCP 连接进行测试，完成后立即释放连接与子进程。
     *
     * @param param      待测试的表单参数
     * @param isAdmin    当前用户是否为管理员
     * @param bypassSsrf 是否豁免 SSRF 内网地址限制
     * @return 测试结果（含连通状态、耗时、服务端信息及发现的工具清单）
     */
    public McpTestResultVo testConnection(McpServerSaveParam param, boolean isAdmin, boolean bypassSsrf) {
        securityValidator.validateParam(param, false, isAdmin, bypassSsrf);

        long startMs = System.currentTimeMillis();
        McpTestResultVo result = new McpTestResultVo();
        McpSyncClient client = null;
        try {
            ResolvedConfig config = ResolvedConfig.fromParam(param, resolveTimeoutSeconds(param.getTimeoutSeconds()));
            client = createAndInitializeClient(config);

            McpSchema.InitializeResult initResult = client.getCurrentInitializationResult();
            if (initResult != null) {
                result.setProtocolVersion(initResult.protocolVersion());
                if (initResult.serverInfo() != null) {
                    result.setServerName(initResult.serverInfo().name());
                    result.setServerVersion(initResult.serverInfo().version());
                }
            }

            List<McpSchema.Tool> tools = listAllTools(client);
            List<McpToolInfoVo> toolVos = tools.stream()
                    .map(t -> new McpToolInfoVo(t.name(), t.description()))
                    .toList();

            result.setSuccess(true);
            result.setTools(toolVos);
            result.setMessage("连接成功，共发现 " + toolVos.size() + " 个工具");
        } catch (Exception e) {
            log.warn("MCP 测试连接失败: type={}, url={}, cmd={}, err={}",
                    param.getTransportType(), param.getUrl(), param.getCommand(), e.getMessage());
            result.setSuccess(false);
            result.setMessage("连接失败: " + extractRootMessage(e));
            result.setTools(Collections.emptyList());
        } finally {
            closeQuietly(client);
            result.setDurationMs(System.currentTimeMillis() - startMs);
        }
        return result;
    }

    /**
     * 解析当前用户全部已启用 MCP 服务的工具回调列表。
     * <p>
     * 多个 MCP 服务通过虚拟线程并发加载；单个 MCP 连接失败时降级跳过并在
     * {@link McpToolResolutionResult#warnings()} 中记录可读提示，不中断主对话流程。
     *
     * @param user 当前用户主体（为 null 或缺少 uid 时直接返回空结果）
     * @return 聚合后的工具回调与降级告警
     */
    public McpToolResolutionResult resolveToolsForUser(UserPrincipal user) {
        if (user == null || user.getId() == null) {
            return McpToolResolutionResult.empty();
        }
        List<AiMcpServer> enabledServers = mcpServerService.findEffectiveEnabledServers(user.getId());
        if (enabledServers.isEmpty()) {
            return McpToolResolutionResult.empty();
        }

        boolean userIsAdmin = user.isAdmin();
        List<CompletableFuture<SingleServerResult>> futures = enabledServers.stream()
                .map(server -> CompletableFuture.supplyAsync(() -> loadServerTools(server, userIsAdmin), resolveExecutor))
                .toList();

        List<ToolCallback> allCallbacks = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (CompletableFuture<SingleServerResult> future : futures) {
            SingleServerResult single = future.join();
            allCallbacks.addAll(single.callbacks());
            if (single.warning() != null) {
                warnings.add(single.warning());
            }
        }
        return new McpToolResolutionResult(allCallbacks, warnings);
    }

    /**
     * 使指定 MCP 服务的缓存连接立即失效并关闭旧连接。
     * <p>
     * 应在 MCP 配置被修改、停用或删除时调用。
     *
     * @param mcpServerId MCP 服务主键 ID
     */
    public void invalidate(Long mcpServerId) {
        if (mcpServerId == null) {
            return;
        }
        CachedMcpClient removed = clientCache.remove(mcpServerId);
        if (removed != null) {
            log.debug("已驱逐 MCP 缓存连接: serverId={}", mcpServerId);
            closeQuietly(removed.client);
        }
    }

    /**
     * 应用停机时清理定时器并关闭全部活跃 MCP 客户端与子进程。
     */
    @PreDestroy
    public void shutdown() {
        cleanupScheduler.shutdownNow();
        resolveExecutor.shutdownNow();
        clientCache.forEach((id, entry) -> closeQuietly(entry.client));
        clientCache.clear();
        serverLocks.clear();
        log.info("MCP 客户端连接池已完成清理");
    }

    /**
     * 加载单个已启用 MCP 服务的工具回调（含运行时 SSRF 二次校验、一次断线重试与故障降级）。
     *
     * @param server      MCP 服务实体
     * @param userIsAdmin 当前调用用户是否为管理员
     * @return 单个服务的加载结果
     */
    private SingleServerResult loadServerTools(AiMcpServer server, boolean userIsAdmin) {
        boolean isPublic = Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(server.getUid());
        try {
            // 运行时二次校验：防止管理员收紧 allowPrivateNetwork 配置后旧个人配置绕过防护
            if (server.getTransportType() != McpTransportType.STDIO) {
                securityValidator.validateRemoteUrl(server.getUrl(), isPublic || userIsAdmin);
            } else if (!isPublic && !userIsAdmin) {
                return SingleServerResult.warn("MCP 服务「" + server.getName() + "」无权使用 STDIO 协议，已跳过");
            }

            List<ToolCallback> callbacks = fetchToolCallbacksWithRetry(server);
            return SingleServerResult.ok(callbacks);
        } catch (Exception e) {
            log.warn("加载 MCP 服务工具失败，降级跳过: serverId={}, name={}, err={}",
                    server.getId(), server.getName(), e.getMessage());
            return SingleServerResult.warn(
                    "MCP 服务「" + server.getName() + "」连接失败，已自动跳过（" + extractRootMessage(e) + "）"
            );
        }
    }

    /**
     * 从缓存或新建客户端拉取工具回调；若复用的旧连接已断连则自动驱逐并重试一次。
     *
     * @param server MCP 服务实体
     * @return 工具回调列表
     */
    private List<ToolCallback> fetchToolCallbacksWithRetry(AiMcpServer server) {
        ResolvedConfig config = ResolvedConfig.fromEntity(server, resolveTimeoutSeconds(server.getTimeoutSeconds()));
        boolean reused = isCachedWithSameFingerprint(server.getId(), config.fingerprint);
        McpSyncClient client = getOrCreateClient(server.getId(), config);
        try {
            return buildToolCallbacks(server.getId(), client);
        } catch (Exception firstEx) {
            if (!reused) {
                invalidate(server.getId());
                throw firstEx;
            }
            // 复用的长连接可能已被远端断开或子进程已退出，清除后重连重试一次
            log.info("复用 MCP 连接拉取工具失败，尝试重建连接: serverId={}, name={}", server.getId(), server.getName());
            invalidate(server.getId());
            McpSyncClient freshClient = getOrCreateClient(server.getId(), config);
            try {
                return buildToolCallbacks(server.getId(), freshClient);
            } catch (Exception secondEx) {
                invalidate(server.getId());
                throw secondEx;
            }
        }
    }

    /**
     * 检查指定服务是否已存在同配置指纹的缓存连接。
     */
    private boolean isCachedWithSameFingerprint(Long serverId, String fingerprint) {
        CachedMcpClient cached = clientCache.get(serverId);
        return cached != null && Objects.equals(cached.fingerprint, fingerprint);
    }

    /**
     * 获取或创建指定 MCP 服务的已初始化客户端（按 serverId 细粒度加锁，避免重复建连）。
     *
     * @param serverId MCP 服务主键 ID
     * @param config   解析后的连接配置
     * @return 已初始化的同步 MCP 客户端
     */
    private McpSyncClient getOrCreateClient(Long serverId, ResolvedConfig config) {
        CachedMcpClient existing = clientCache.get(serverId);
        if (existing != null && Objects.equals(existing.fingerprint, config.fingerprint)) {
            existing.touch();
            return existing.client;
        }

        Object lock = serverLocks.computeIfAbsent(serverId, _ -> new Object());
        synchronized (lock) {
            CachedMcpClient current = clientCache.get(serverId);
            if (current != null && Objects.equals(current.fingerprint, config.fingerprint)) {
                current.touch();
                return current.client;
            }
            if (current != null) {
                clientCache.remove(serverId, current);
                closeQuietly(current.client);
            }
            McpSyncClient created = createAndInitializeClient(config);
            clientCache.put(serverId, new CachedMcpClient(created, config.fingerprint));
            return created;
        }
    }

    /**
     * 将 MCP 服务端工具列表封装为 Spring AI {@link ToolCallback}，并附加防冲突、符合 LLM 规范的前缀。
     *
     * @param serverId MCP 服务 ID
     * @param client   已初始化的 MCP 客户端
     * @return 工具回调列表
     */
    private List<ToolCallback> buildToolCallbacks(Long serverId, McpSyncClient client) {
        List<McpSchema.Tool> tools = listAllTools(client);
        List<ToolCallback> callbacks = new ArrayList<>(tools.size());
        for (McpSchema.Tool tool : tools) {
            String safeName = buildPrefixedToolName(serverId, tool.name());
            ToolCallback callback = SyncMcpToolCallback.builder()
                    .mcpClient(client)
                    .tool(tool)
                    .prefixedToolName(safeName)
                    .build();
            callbacks.add(callback);
        }
        return callbacks;
    }

    /**
     * 分页拉取 MCP 服务端声明的全部工具。
     *
     * @param client 已初始化的 MCP 客户端
     * @return 完整工具列表
     */
    private List<McpSchema.Tool> listAllTools(McpSyncClient client) {
        List<McpSchema.Tool> all = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < MAX_TOOL_LIST_PAGES; page++) {
            McpSchema.ListToolsResult res = cursor == null ? client.listTools() : client.listTools(cursor);
            if (res == null) {
                break;
            }
            if (res.tools() != null) {
                all.addAll(res.tools());
            }
            cursor = res.nextCursor();
            if (!SfcStringUtils.hasText(cursor)) {
                break;
            }
        }
        return all;
    }

    /**
     * 创建并完成 {@code initialize} 握手的 MCP 同步客户端；失败时保证释放底层资源。
     *
     * @param config 连接配置
     * @return 已完成初始化握手的客户端
     */
    private McpSyncClient createAndInitializeClient(ResolvedConfig config) {
        Duration timeout = Duration.ofSeconds(config.timeoutSeconds);
        McpClientTransport transport = createTransport(config, timeout);
        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(McpSchema.Implementation.builder("sfc-ai-service", "1.0.0").build())
                .requestTimeout(timeout)
                .initializationTimeout(timeout)
                .build();
        try {
            client.initialize();
            return client;
        } catch (Exception e) {
            closeQuietly(client);
            throw e;
        }
    }

    /**
     * 按传输类型构造对应的 MCP 客户端传输层。
     *
     * @param config  解析后的连接配置
     * @param timeout 连接与请求超时时间
     * @return MCP 客户端传输层实例
     */
    private McpClientTransport createTransport(ResolvedConfig config, Duration timeout) {
        return switch (config.transportType) {
            case STREAMABLE_HTTP -> buildStreamableHttpTransport(config, timeout);
            case SSE -> buildSseTransport(config, timeout);
            case STDIO -> buildStdioTransport(config);
        };
    }

    /**
     * 构建 Streamable HTTP 传输层。
     */
    private McpClientTransport buildStreamableHttpTransport(ResolvedConfig config, Duration timeout) {
        ParsedEndpoint parsed = parseHttpEndpoint(config.url);
        HttpClientStreamableHttpTransport.Builder builder = HttpClientStreamableHttpTransport.builder(parsed.baseUri())
                .connectTimeout(timeout)
                .openConnectionOnStartup(false);
        if (parsed.endpoint() != null) {
            builder.endpoint(parsed.endpoint());
        }
        if (!config.headers.isEmpty()) {
            builder.addHttpRequestCustomizer(buildHeaderCustomizer(config.headers));
        }
        return builder.build();
    }

    /**
     * 构建传统 SSE 传输层（兼容仍使用旧版 SSE 协议的 MCP 服务端）。
     */
    @SuppressWarnings("deprecation")
    private McpClientTransport buildSseTransport(ResolvedConfig config, Duration timeout) {
        ParsedEndpoint parsed = parseHttpEndpoint(config.url);
        HttpClientSseClientTransport.Builder builder = HttpClientSseClientTransport.builder(parsed.baseUri())
                .connectTimeout(timeout);
        if (parsed.endpoint() != null) {
            builder.sseEndpoint(parsed.endpoint());
        }
        if (!config.headers.isEmpty()) {
            builder.addHttpRequestCustomizer(buildHeaderCustomizer(config.headers));
        }
        return builder.build();
    }

    /**
     * 构建 STDIO 子进程传输层。
     */
    private McpClientTransport buildStdioTransport(ResolvedConfig config) {
        ServerParameters.Builder builder = ServerParameters.builder(config.command);
        if (!config.args.isEmpty()) {
            builder.args(config.args);
        }
        if (!config.env.isEmpty()) {
            builder.env(config.env);
        }
        StdioClientTransport transport = new StdioClientTransport(builder.build(), McpJsonDefaults.getMapper());
        transport.setStdErrorHandler(line -> log.debug("[MCP STDIO stderr] cmd={} | {}", config.command, line));
        return transport;
    }

    /**
     * 将自定义请求头封装为 MCP HTTP 请求定制器。
     */
    private static McpSyncHttpClientRequestCustomizer buildHeaderCustomizer(Map<String, String> headers) {
        return (requestBuilder, method, endpoint, body, context) ->
                headers.forEach((k, v) -> {
                    if (SfcStringUtils.hasText(k) && v != null) {
                        requestBuilder.header(k.trim(), v);
                    }
                });
    }

    /**
     * 拆分用户填写的完整 HTTP(S) URL 为 origin（baseUri）与相对 endpoint（path + query）。
     * 若用户仅填写根域名（无子路径且无查询参数），endpoint 返回 null 以沿用协议默认路径（/mcp 或 /sse）。
     *
     * @param rawUrl 用户输入的完整 URL
     * @return 拆分后的 baseUri 与可选 endpoint
     */
    static ParsedEndpoint parseHttpEndpoint(String rawUrl) {
        URI uri = URI.create(rawUrl.trim());
        StringBuilder base = new StringBuilder();
        base.append(uri.getScheme()).append("://").append(uri.getRawAuthority());

        String rawPath = uri.getRawPath();
        String rawQuery = uri.getRawQuery();
        boolean hasExplicitPath = rawPath != null && !rawPath.isEmpty() && !"/".equals(rawPath);
        boolean hasQuery = rawQuery != null && !rawQuery.isEmpty();

        if (!hasExplicitPath && !hasQuery) {
            return new ParsedEndpoint(base.toString(), null);
        }
        String pathPart = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        String endpoint = hasQuery ? pathPart + "?" + rawQuery : pathPart;
        return new ParsedEndpoint(base.toString(), endpoint);
    }

    /**
     * 生成符合主流 LLM 工具名约束（仅含 {@code [a-zA-Z0-9_-]} 且不超过 64 字符）的安全工具名，
     * 通过服务 ID 前缀防止多个 MCP 之间或与内建工具重名。
     *
     * @param serverId     MCP 服务 ID
     * @param originalName MCP 服务端原始工具名
     * @return 安全工具名
     */
    static String buildPrefixedToolName(Long serverId, String originalName) {
        String prefix = "mcp_" + serverId + "_";
        String sanitized = (originalName == null ? "tool" : originalName)
                .replaceAll("[^a-zA-Z0-9_-]", "_");
        if (sanitized.isEmpty()) {
            sanitized = "tool";
        }
        String candidate = prefix + sanitized;
        if (candidate.length() <= MAX_TOOL_NAME_LENGTH) {
            return candidate;
        }
        String hash = shortHash(serverId + ":" + originalName);
        int keepLen = Math.max(1, MAX_TOOL_NAME_LENGTH - prefix.length() - 1 - hash.length());
        return prefix + sanitized.substring(0, Math.min(keepLen, sanitized.length())) + "_" + hash;
    }

    /**
     * 计算 8 位短十六进制摘要，用于超长工具名截断时防冲突。
     */
    private static String shortHash(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    /**
     * 定时驱逐超过空闲 TTL 的缓存 MCP 客户端，防止长连接与 STDIO 子进程常驻泄漏。
     */
    private void evictIdleClients() {
        long ttlMs = Math.max(60, properties.getClientIdleTtlSeconds()) * 1000L;
        long now = System.currentTimeMillis();
        clientCache.forEach((serverId, entry) -> {
            if (now - entry.lastUsedAt > ttlMs) {
                if (clientCache.remove(serverId, entry)) {
                    log.debug("回收空闲超时的 MCP 客户端: serverId={}", serverId);
                    closeQuietly(entry.client);
                }
            }
        });
    }

    /**
     * 解析有效超时秒数（为空或越界时回退到系统默认值与上限之间）。
     */
    private int resolveTimeoutSeconds(Integer configured) {
        int defaultVal = Math.max(1, properties.getDefaultTimeoutSeconds());
        int maxVal = Math.max(defaultVal, properties.getMaxTimeoutSeconds());
        if (configured == null || configured < 1) {
            return defaultVal;
        }
        return Math.min(configured, maxVal);
    }

    /**
     * 静默关闭 MCP 客户端，优先优雅关闭，失败时强制关闭。
     */
    private static void closeQuietly(McpSyncClient client) {
        if (client == null) {
            return;
        }
        try {
            if (!client.closeGracefully()) {
                client.close();
            }
        } catch (Exception e) {
            try {
                client.close();
            } catch (Exception ignored) {
                log.debug("关闭 MCP 客户端时发生异常", ignored);
            }
        }
    }

    /**
     * 提取最深层的可读错误原因。
     */
    private static String extractRootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return SfcStringUtils.hasText(msg) ? msg : cur.getClass().getSimpleName();
    }

    /**
     * HTTP 端点拆分结果。
     */
    record ParsedEndpoint(String baseUri, String endpoint) {
    }

    /**
     * 聚合工具解析结果。
     *
     * @param callbacks 成功加载的 MCP 工具回调列表
     * @param warnings  降级跳过的 MCP 服务告警文案列表
     */
    public record McpToolResolutionResult(List<ToolCallback> callbacks, List<String> warnings) {

        /**
         * 返回空结果实例。
         */
        public static McpToolResolutionResult empty() {
            return new McpToolResolutionResult(List.of(), List.of());
        }
    }

    /**
     * 单个 MCP 服务加载结果。
     */
    private record SingleServerResult(List<ToolCallback> callbacks, String warning) {

        static SingleServerResult ok(List<ToolCallback> callbacks) {
            return new SingleServerResult(callbacks, null);
        }

        static SingleServerResult warn(String warning) {
            return new SingleServerResult(List.of(), warning);
        }
    }

    /**
     * 缓存的 MCP 客户端条目。
     */
    private static final class CachedMcpClient {
        final McpSyncClient client;
        final String fingerprint;
        volatile long lastUsedAt;

        CachedMcpClient(McpSyncClient client, String fingerprint) {
            this.client = client;
            this.fingerprint = fingerprint;
            this.lastUsedAt = System.currentTimeMillis();
        }

        void touch() {
            this.lastUsedAt = System.currentTimeMillis();
        }
    }

    /**
     * 归一化后的连接配置及变更指纹。
     */
    private record ResolvedConfig(
            McpTransportType transportType,
            String url,
            Map<String, String> headers,
            String command,
            List<String> args,
            Map<String, String> env,
            int timeoutSeconds,
            String fingerprint
    ) {

        static ResolvedConfig fromEntity(AiMcpServer server, int timeoutSeconds) {
            Map<String, String> headers = McpServerDetailVo.parseMap(server.getHeaders());
            List<String> args = McpServerDetailVo.parseList(server.getArgs());
            Map<String, String> env = McpServerDetailVo.parseMap(server.getEnv());
            String fp = String.join("|",
                    String.valueOf(server.getTransportType()),
                    String.valueOf(server.getUrl()),
                    String.valueOf(server.getHeaders()),
                    String.valueOf(server.getCommand()),
                    String.valueOf(server.getArgs()),
                    String.valueOf(server.getEnv()),
                    String.valueOf(timeoutSeconds)
            );
            return new ResolvedConfig(
                    server.getTransportType(),
                    server.getUrl(),
                    headers,
                    server.getCommand(),
                    args,
                    env,
                    timeoutSeconds,
                    fp
            );
        }

        static ResolvedConfig fromParam(McpServerSaveParam param, int timeoutSeconds) {
            Map<String, String> headers = param.getHeaders() != null ? param.getHeaders() : Collections.emptyMap();
            List<String> args = param.getArgs() != null ? param.getArgs() : Collections.emptyList();
            Map<String, String> env = param.getEnv() != null ? param.getEnv() : Collections.emptyMap();
            return new ResolvedConfig(
                    param.getTransportType(),
                    param.getUrl(),
                    headers,
                    param.getCommand(),
                    args,
                    env,
                    timeoutSeconds,
                    "ephemeral"
            );
        }
    }
}
