package com.sfc.ai.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.sfc.cloud.model.SfcFileInfo;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import feign.Response;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP 工具中 {@code {{base64File:{...}}}} 引用的无状态解析、额度控制与流式展开支持。
 */
final class Base64ReferenceSupport {

    /** 无引用标记时的空字节数组。 */
    private static final byte[] EMPTY_BYTES = new byte[0];

    /** 引用标记前缀。 */
    static final String MARKER_PREFIX = "{{base64File:";

    /** 引用标记末尾的两个右花括号。 */
    private static final String MARKER_SUFFIX = "}}";

    /** 引用载荷仅允许的字段集合。 */
    private static final List<String> REFERENCE_FIELDS = List.of("disk", "path", "name");

    /** 流式读取网盘源文件的缓冲区大小（3 的倍数，便于直接喂给 Base64 编码器）。 */
    private static final int STREAM_BUFFER_SIZE = 24 * 1024;

    /** 纯 JSON 处理使用的独立 ObjectMapper，避免共享 Mapper 的 Long→String 配置改变 JSON 数值类型。 */
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    /** 严格 JSON 读取器：拒绝尾随内容。 */
    private static final ObjectReader STRICT_JSON_READER = JSON_MAPPER.reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * 工具类不允许实例化。
     */
    private Base64ReferenceSupport() {
    }

    /**
     * 已解析并校验存在的网盘源文件。
     *
     * @param uid          文件所属用户 ID
     * @param disk         规范化后的盘符：public 或 private
     * @param path         文件所在目录路径
     * @param name         文件名
     * @param fullPath     含文件名的完整路径
     * @param expectedSize 元数据中的文件字节数；未知时为 -1
     */
    record ResolvedFile(long uid, String disk, String path, String name,
                        String fullPath, long expectedSize) {
    }

    /**
     * 字符串插值片段：普通文本或网盘文件 Base64 引用。
     */
    sealed interface TextPart permits LiteralPart, FilePart {
    }

    /**
     * 普通文本片段。
     *
     * @param text 文本内容
     */
    record LiteralPart(String text) implements TextPart {
    }

    /**
     * 已解析的网盘文件引用片段。
     *
     * @param file 源文件信息
     */
    record FilePart(ResolvedFile file) implements TextPart {
    }

    /**
     * JSON 模板展开后的请求体及是否包含文件引用。
     *
     * @param body               流式请求体
     * @param hasFileReferences  是否包含至少一个文件引用
     */
    record JsonTemplateBody(RequestBody body, boolean hasFileReferences) {
    }

    /**
     * 单次请求的引用解析上下文：缓存源文件元数据并统一扣减展开额度。
     */
    static final class Context {

        /** sfc-core 网盘文件客户端。 */
        private final SfcCoreFileClient fileClient;

        /** 单次请求允许展开的源文件总字节数。 */
        private final long maxSourceBytes;

        /** 尚未被已解析引用预留的源文件字节额度。 */
        private long remainingSourceBytes;

        /** 同一次请求内按盘符、目录、文件名缓存已解析的源文件元数据。 */
        private final Map<String, ResolvedFile> resolvedCache = new HashMap<>();

        /**
         * 构造单次请求的引用解析上下文。
         *
         * @param fileClient     sfc-core 网盘文件客户端
         * @param maxSourceBytes 单次请求所有引用展开的源文件总字节上限
         */
        Context(SfcCoreFileClient fileClient, long maxSourceBytes) {
            this.fileClient = fileClient;
            this.maxSourceBytes = Math.max(0L, maxSourceBytes);
            this.remainingSourceBytes = this.maxSourceBytes;
        }

        /**
         * 解析并预留一次文件引用对应的源文件字节额度。
         *
         * @param disk 网盘类型，public 或 private
         * @param path 文件所在目录路径
         * @param name 文件名
         * @return 已解析的源文件信息
         * @throws SfcJsonException 参数非法、文件不存在、非文件或超过额度时抛出
         */
        synchronized ResolvedFile resolveAndReserve(String disk, String path, String name) {
            if (!SfcStringUtils.hasText(disk)) {
                throw new SfcJsonException(400, "引用标记中的 disk 不能为空");
            }
            if (!SfcStringUtils.hasText(path)) {
                throw new SfcJsonException(400, "引用标记中的 path 不能为空");
            }
            NetDiskToolUtils.validateSingleFileName(name, "引用标记中的 name");
            String normalizedDisk = disk.trim();
            String cacheKey = normalizedDisk + '\u0000' + path + '\u0000' + name;
            ResolvedFile file = resolvedCache.get(cacheKey);
            if (file == null) {
                long uid = NetDiskToolUtils.resolveUidOrThrow(normalizedDisk);
                SfcFileInfo info = NetDiskToolUtils.requireFile(fileClient, uid, normalizedDisk, path, name);
                Long size = info.getSize();
                long expectedSize = size == null || size < 0 ? -1L : size;
                file = new ResolvedFile(uid, normalizedDisk, path, name,
                        SfcStringUtils.appendPath(path, name), expectedSize);
                resolvedCache.put(cacheKey, file);
            }
            if (file.expectedSize() >= 0) {
                reserveKnown(file.expectedSize());
            }
            return file;
        }

        /**
         * 扣除大小未知源文件在流式读取时实际消耗的字节额度。
         *
         * @param bytes 本次读取到的源字节数
         * @throws SfcJsonException 超过总字节上限时抛出
         */
        synchronized void consumeUnknownSourceBytes(long bytes) {
            reserveKnown(bytes);
        }

        /**
         * 从剩余额度中扣除指定字节数。
         *
         * @param bytes 需要扣除的字节数
         * @throws SfcJsonException 剩余额度不足时抛出
         */
        private void reserveKnown(long bytes) {
            if (bytes > remainingSourceBytes) {
                throw new SfcJsonException(413,
                        "单次请求所有文件引用展开的源字节总量超过上限 " + maxSourceBytes + " 字节");
            }
            remainingSourceBytes -= bytes;
        }

        /**
         * 发起网盘源文件下载请求；调用方负责关闭响应。
         *
         * @param file 已解析的源文件
         * @return Feign 原始下载响应
         */
        private Response download(ResolvedFile file) {
            return fileClient.download(file.uid(), file.fullPath());
        }
    }

    /**
     * 解析值中的全部引用标记，并解析、预留每个文件引用。
     *
     * @param value   待解析的逻辑文本
     * @param context 单次请求的引用上下文
     * @return 文本与文件片段列表
     * @throws SfcJsonException 文本为空、标记语法非法或引用不可用时抛出
     */
    static List<TextPart> parseText(String value, Context context) {
        if (value == null) {
            throw new SfcJsonException(400, "引用文本不能为空");
        }
        List<TextPart> parts = new ArrayList<>();
        int literalStart = 0;
        int searchFrom = 0;
        while (true) {
            int markerIndex = value.indexOf(MARKER_PREFIX, searchFrom);
            if (markerIndex < 0) {
                break;
            }
            int slashCount = 0;
            for (int i = markerIndex - 1; i >= 0 && value.charAt(i) == '\\'; i--) {
                slashCount++;
            }
            if ((slashCount & 1) == 1) {
                appendLiteral(parts, value.substring(literalStart, markerIndex - 1));
                literalStart = markerIndex;
                searchFrom = markerIndex + MARKER_PREFIX.length();
                continue;
            }
            appendLiteral(parts, value.substring(literalStart, markerIndex));
            ParsedMarker marker = parseMarkerAt(value, markerIndex);
            ResolvedFile file = context.resolveAndReserve(marker.disk(), marker.path(), marker.name());
            parts.add(new FilePart(file));
            literalStart = marker.endExclusive();
            searchFrom = marker.endExclusive();
        }
        appendLiteral(parts, value.substring(literalStart));
        return parts;
    }

    /**
     * 判断片段列表中是否包含文件引用。
     *
     * @param parts 文本与文件片段列表
     * @return 至少包含一个文件引用时返回 true
     */
    static boolean hasFileParts(List<TextPart> parts) {
        for (TextPart part : parts) {
            if (part instanceof FilePart) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将片段列表展开为普通字符串，所有文件引用会被读取并编码进结果。
     *
     * @param parts    文本与文件片段列表
     * @param context  单次请求的引用上下文
     * @param maxChars 允许的结果最大字符数
     * @param label    超限错误中使用的场景说明
     * @return 展开后的字符串
     */
    static String materializeText(List<TextPart> parts, Context context, long maxChars, String label) {
        long limit = Math.max(0L, maxChars);
        StringBuilder result = new StringBuilder();
        for (TextPart part : parts) {
            if (part instanceof LiteralPart(String text)) {
                if (result.length() + text.length() > limit) {
                    throw new SfcJsonException(413, label + " 超过上限 " + limit + " 字节/字符");
                }
                result.append(text);
                continue;
            }
            ResolvedFile file = ((FilePart) part).file();
            long remainingChars = limit - result.length();
            long maxRawBytes = (remainingChars / 4L) * 3L;
            byte[] source = readSourceBytes(file, context, maxRawBytes,
                    label + " 的 Base64 结果超过上限 " + limit + " 字节/字符");
            String encoded = Base64.getEncoder().encodeToString(source);
            if (encoded.length() > remainingChars) {
                throw new SfcJsonException(413, label + " 超过上限 " + limit + " 字节/字符");
            }
            result.append(encoded);
        }
        return result.toString();
    }

    /**
     * 将片段列表转换为可直接写入请求体的分段请求体。
     *
     * @param contentType 请求体 Content-Type；多部分普通表单字段可为 null
     * @param parts       文本与文件片段列表
     * @param context     单次请求的引用上下文
     * @return 分段流式请求体
     */
    static RequestBody segmentedBody(MediaType contentType, List<TextPart> parts, Context context) {
        SegmentBuilder builder = new SegmentBuilder();
        for (TextPart part : parts) {
            if (part instanceof LiteralPart(String text)) {
                builder.addLiteral(text.getBytes(StandardCharsets.UTF_8));
            } else {
                builder.addFile(((FilePart) part).file());
            }
        }
        return new SegmentedRequestBody(contentType, builder.build(), context);
    }

    /**
     * 校验 JSON 模板并构建按 JSON 字符串转义规则展开引用标记的流式请求体。
     *
     * @param template    JSON 模板字符串
     * @param contentType 请求体 Content-Type
     * @param context     单次请求的引用上下文
     * @return 请求体及是否包含文件引用的标记
     * @throws SfcJsonException 模板为空、JSON 非法或引用非法时抛出
     */
    static JsonTemplateBody buildJsonTemplateBody(String template, MediaType contentType, Context context) {
        if (!SfcStringUtils.hasText(template)) {
            throw new SfcJsonException(400, "jsonBody 不能为空");
        }
        JsonNode root;
        try {
            root = STRICT_JSON_READER.readTree(template);
        } catch (IOException e) {
            throw new SfcJsonException(400, "jsonBody 不是合法 JSON: " + Base64Support.messageOf(e));
        }
        if (root == null || root.isMissingNode()) {
            throw new SfcJsonException(400, "jsonBody 不是合法 JSON");
        }
        SegmentBuilder builder = new SegmentBuilder();
        writeJsonNode(root, builder, context);
        List<OutputSegment> segments = builder.build();
        boolean hasFileReferences = segments.stream().anyMatch(FileSegment.class::isInstance);
        return new JsonTemplateBody(new SegmentedRequestBody(contentType, segments, context), hasFileReferences);
    }

    /**
     * 读取网盘源文件的全部字节，并执行字节上限、元数据大小一致性与请求总额度校验。
     *
     * @param file          已解析的源文件
     * @param context       单次请求的引用上下文
     * @param maxRawBytes   调用方允许的源字节上限
     * @param limitMessage  超过上限时的错误消息
     * @return 源文件完整字节
     */
    static byte[] readSourceBytes(ResolvedFile file, Context context,
                                  long maxRawBytes, String limitMessage) {
        long fileLimit = Math.max(0L, maxRawBytes);
        if (file.expectedSize() >= 0 && file.expectedSize() > fileLimit) {
            throw new SfcJsonException(413, limitMessage);
        }
        try (Response response = context.download(file)) {
            if (response.status() == 404) {
                throw new SfcJsonException(404, "网盘源文件不存在: " + file.fullPath());
            }
            if (response.status() != 200) {
                throw new SfcJsonException(502, "读取网盘源文件失败[HTTP " + response.status() + "]: "
                        + file.fullPath());
            }
            Response.Body body = response.body();
            try (InputStream input = body == null ? InputStream.nullInputStream() : body.asInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream(
                         (int) Math.min(fileLimit, 8192L))) {
                byte[] buffer = new byte[STREAM_BUFFER_SIZE];
                long total = 0L;
                int length;
                while ((length = input.read(buffer)) != -1) {
                    if (length == 0) {
                        continue;
                    }
                    if (total + length > fileLimit) {
                        throw new SfcJsonException(413, limitMessage);
                    }
                    if (file.expectedSize() < 0) {
                        context.consumeUnknownSourceBytes(length);
                    }
                    total += length;
                    output.write(buffer, 0, length);
                }
                if (file.expectedSize() >= 0 && total != file.expectedSize()) {
                    throw new SfcJsonException(502, "网盘源文件大小与元数据不一致: " + file.fullPath());
                }
                return output.toByteArray();
            }
        } catch (IOException e) {
            throw new SfcJsonException(502, "读取网盘源文件失败: " + Base64Support.messageOf(e));
        }
    }

    /**
     * 将网盘源文件按原始字节流式写入请求体。
     *
     * @param file    已解析的源文件
     * @param sink    请求体输出
     * @param context 单次请求的引用上下文
     * @throws IOException 读取源文件或写入请求体失败时抛出
     */
    static void writeRawFile(ResolvedFile file, BufferedSink sink, Context context) throws IOException {
        try (Response response = context.download(file)) {
            validateDownloadResponse(response, file);
            Response.Body body = response.body();
            try (InputStream input = body == null ? InputStream.nullInputStream() : body.asInputStream()) {
                byte[] buffer = new byte[STREAM_BUFFER_SIZE];
                long total = 0L;
                int length;
                while ((length = input.read(buffer)) != -1) {
                    if (length == 0) {
                        continue;
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("上传已中断");
                    }
                    total += length;
                    if (file.expectedSize() >= 0) {
                        if (total > file.expectedSize()) {
                            throw new IOException("网盘源文件大小与元数据不一致: " + file.fullPath());
                        }
                    } else {
                        context.consumeUnknownSourceBytes(length);
                    }
                    sink.write(buffer, 0, length);
                }
                if (file.expectedSize() >= 0 && total != file.expectedSize()) {
                    throw new IOException("网盘源文件大小与元数据不一致: " + file.fullPath());
                }
            }
        }
    }

    /**
     * 将网盘源文件流式 Base64 编码并写入请求体，不构造完整 Base64 字符串。
     *
     * @param file    已解析的源文件
     * @param sink    请求体输出
     * @param context 单次请求的引用上下文
     * @throws IOException 读取源文件或写入请求体失败时抛出
     */
    static void writeBase64File(ResolvedFile file, BufferedSink sink, Context context) throws IOException {
        try (Response response = context.download(file)) {
            validateDownloadResponse(response, file);
            Response.Body body = response.body();
            try (InputStream input = body == null ? InputStream.nullInputStream() : body.asInputStream()) {
                long[] total = {0L};
                OutputStream rawSink = sink.outputStream();
                Base64Support.writeBase64Stream(input, rawSink, length -> {
                    total[0] += length;
                    if (file.expectedSize() >= 0) {
                        if (total[0] > file.expectedSize()) {
                            throw new StreamingSourceSizeException("网盘源文件大小与元数据不一致: " + file.fullPath());
                        }
                    } else {
                        context.consumeUnknownSourceBytes(length);
                    }
                });
                if (file.expectedSize() >= 0 && total[0] != file.expectedSize()) {
                    throw new IOException("网盘源文件大小与元数据不一致: " + file.fullPath());
                }
            } catch (StreamingSourceSizeException e) {
                throw new IOException(e.getMessage());
            }
        }
    }

    /**
     * 校验下载响应状态与正文，失败时抛出 IOException。
     *
     * @param response 下载响应
     * @param file     已解析的源文件
     * @throws IOException 文件不存在或下载失败时抛出
     */
    private static void validateDownloadResponse(Response response, ResolvedFile file) throws IOException {
        if (response.status() == 404) {
            throw new IOException("网盘源文件不存在: " + file.fullPath());
        }
        if (response.status() != 200) {
            throw new IOException("读取网盘源文件失败[HTTP " + response.status() + "]: " + file.fullPath());
        }
    }

    /**
     * 解析指定位置的引用标记并校验其 JSON 载荷。
     *
     * @param value       包含标记的文本
     * @param markerIndex 标记前缀的起始位置
     * @return 解析后的盘符、路径、文件名与标记结束位置
     */
    private static ParsedMarker parseMarkerAt(String value, int markerIndex) {
        int payloadStart = markerIndex + MARKER_PREFIX.length();
        if (payloadStart >= value.length() || value.charAt(payloadStart) != '{') {
            throw malformedMarker();
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        int objectEnd = -1;
        for (int i = payloadStart; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            } else if (ch == '{') {
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0) {
                    objectEnd = i;
                    break;
                }
                if (depth < 0) {
                    throw malformedMarker();
                }
            }
        }
        if (objectEnd < 0 || objectEnd + MARKER_SUFFIX.length() >= value.length()
                || !value.startsWith(MARKER_SUFFIX, objectEnd + 1)) {
            throw malformedMarker();
        }
        String payload = value.substring(payloadStart, objectEnd + 1);
        JsonNode node;
        try {
            node = STRICT_JSON_READER.readTree(payload);
        } catch (IOException e) {
            throw malformedMarker();
        }
        if (node == null || !node.isObject() || node.size() != REFERENCE_FIELDS.size()) {
            throw malformedMarker();
        }
        String disk = null;
        String path = null;
        String name = null;
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            if (!REFERENCE_FIELDS.contains(field.getKey())) {
                throw malformedMarker();
            }
            JsonNode fieldValue = field.getValue();
            if (fieldValue == null || !fieldValue.isTextual()) {
                throw malformedMarker();
            }
            switch (field.getKey()) {
                case "disk" -> disk = fieldValue.textValue();
                case "path" -> path = fieldValue.textValue();
                case "name" -> name = fieldValue.textValue();
                default -> throw malformedMarker();
            }
        }
        if (!SfcStringUtils.hasText(disk) || !SfcStringUtils.hasText(path)
                || !SfcStringUtils.hasText(name)) {
            throw malformedMarker();
        }
        return new ParsedMarker(disk, path, name, objectEnd + 1 + MARKER_SUFFIX.length());
    }

    /**
     * 构造引用标记格式错误异常。
     *
     * @return 400 业务异常
     */
    private static SfcJsonException malformedMarker() {
        return new SfcJsonException(400,
                "Base64 文件引用标记格式非法，应为 {{base64File:{\"disk\":\"public|private\","
                        + "\"path\":\"/目录\",\"name\":\"文件名\"}}}");
    }

    /**
     * 向片段列表追加非空普通文本片段。
     *
     * @param parts 片段列表
     * @param text  普通文本
     */
    private static void appendLiteral(List<TextPart> parts, String text) {
        if (!text.isEmpty()) {
            parts.add(new LiteralPart(text));
        }
    }

    /**
     * 将 JsonNode 逐节点写入分段构建器，字符串值使用带 JSON 转义的引用展开。
     *
     * @param node    当前 JSON 节点
     * @param builder 分段构建器
     * @param context 单次请求的引用上下文
     */
    private static void writeJsonNode(JsonNode node, SegmentBuilder builder, Context context) {
        if (node.isObject()) {
            builder.addAscii("{");
            boolean first = true;
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                if (!first) {
                    builder.addAscii(",");
                }
                first = false;
                builder.addLiteral(jsonBytes(field.getKey(), true));
                builder.addAscii(":");
                writeJsonNode(field.getValue(), builder, context);
            }
            builder.addAscii("}");
            return;
        }
        if (node.isArray()) {
            builder.addAscii("[");
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    builder.addAscii(",");
                }
                writeJsonNode(node.get(i), builder, context);
            }
            builder.addAscii("]");
            return;
        }
        if (node.isTextual()) {
            List<TextPart> parts = parseText(node.textValue(), context);
            builder.addAscii("\"");
            for (TextPart part : parts) {
                if (part instanceof LiteralPart(String text)) {
                    builder.addLiteral(jsonBytes(text, false));
                } else {
                    builder.addFile(((FilePart) part).file());
                }
            }
            builder.addAscii("\"");
            return;
        }
        builder.addLiteral(toJsonBytes(node));
    }

    /**
     * 将一个字符串编码为 JSON 字符串字节，或仅编码其引号内部内容。
     *
     * @param text          字符串
     * @param includeQuotes 是否保留首尾双引号
     * @return JSON 转义后的 UTF-8 字节
     */
    private static byte[] jsonBytes(String text, boolean includeQuotes) {
        try {
            byte[] quoted = JSON_MAPPER.writeValueAsBytes(text);
            if (includeQuotes) {
                return quoted;
            }
            return quoted.length <= 2 ? EMPTY_BYTES : Arrays.copyOfRange(quoted, 1, quoted.length - 1);
        } catch (JsonProcessingException e) {
            throw new SfcJsonException(500, "JSON 字符串转义失败: " + Base64Support.messageOf(e));
        }
    }

    /**
     * 将普通 JSON 标量节点序列化为 UTF-8 JSON 字节。
     *
     * @param node JSON 标量节点
     * @return JSON 字节
     */
    private static byte[] toJsonBytes(JsonNode node) {
        try {
            return JSON_MAPPER.writeValueAsBytes(node);
        } catch (JsonProcessingException e) {
            throw new SfcJsonException(400, "jsonBody 节点序列化失败: " + Base64Support.messageOf(e));
        }
    }

    /**
     * 已解析的引用标记。
     *
     * @param disk         网盘类型
     * @param path         文件所在目录
     * @param name         文件名
     * @param endExclusive 标记结束后的下一个字符下标
     */
    private record ParsedMarker(String disk, String path, String name, int endExclusive) {
    }

    /**
     * 请求体输出片段。
     */
    private sealed interface OutputSegment permits LiteralSegment, FileSegment {
    }

    /**
     * 字面量字节片段。
     *
     * @param bytes 已编码好的字节
     */
    private record LiteralSegment(byte[] bytes) implements OutputSegment {
    }

    /**
     * 网盘源文件 Base64 片段。
     *
     * @param file 源文件信息
     */
    private record FileSegment(ResolvedFile file) implements OutputSegment {
    }

    /**
     * 合并相邻字面量并收集文件片段的分段构建器。
     */
    private static final class SegmentBuilder {

        /** 已收集的输出片段。 */
        private final List<OutputSegment> segments = new ArrayList<>();

        /**
         * 追加字面量字节；与上一字面量相邻时自动合并。
         *
         * @param bytes 字面量字节
         */
        void addLiteral(byte[] bytes) {
            if (bytes.length == 0) {
                return;
            }
            if (!segments.isEmpty() && segments.getLast() instanceof LiteralSegment(byte[] previous)) {
                byte[] merged = Arrays.copyOf(previous, previous.length + bytes.length);
                System.arraycopy(bytes, 0, merged, previous.length, bytes.length);
                segments.set(segments.size() - 1, new LiteralSegment(merged));
            } else {
                segments.add(new LiteralSegment(bytes));
            }
        }

        /**
         * 追加 ASCII 结构文本的 UTF-8 字节。
         *
         * @param ascii ASCII 文本
         */
        void addAscii(String ascii) {
            addLiteral(ascii.getBytes(StandardCharsets.US_ASCII));
        }

        /**
         * 追加文件 Base64 片段。
         *
         * @param file 源文件信息
         */
        void addFile(ResolvedFile file) {
            segments.add(new FileSegment(file));
        }

        /**
         * 返回不可变的片段列表。
         *
         * @return 输出片段列表
         */
        List<OutputSegment> build() {
            return List.copyOf(segments);
        }
    }

    /**
     * 按字面量片段与流式 Base64 文件片段写出请求体的 RequestBody。
     */
    private static final class SegmentedRequestBody extends RequestBody {

        /** 请求体 Content-Type，可为 null。 */
        private final MediaType contentType;

        /** 输出片段列表。 */
        private final List<OutputSegment> segments;

        /** 单次请求的引用上下文。 */
        private final Context context;

        /** 是否包含需要远程读取文件的片段。 */
        private final boolean oneShot;

        /**
         * 构造分段流式请求体。
         *
         * @param contentType 请求体 Content-Type，可为 null
         * @param segments    输出片段列表
         * @param context     单次请求的引用上下文
         */
        private SegmentedRequestBody(MediaType contentType, List<OutputSegment> segments, Context context) {
            this.contentType = contentType;
            this.segments = segments;
            this.context = context;
            this.oneShot = segments.stream().anyMatch(FileSegment.class::isInstance);
        }

        /**
         * 返回请求体 Content-Type。
         *
         * @return Content-Type，可为 null
         */
        @Override
        public MediaType contentType() {
            return contentType;
        }

        /**
         * 计算请求体字节长度；存在大小未知的源文件时返回 -1。
         *
         * @return 请求体字节长度或 -1
         */
        @Override
        public long contentLength() {
            long total = 0L;
            for (OutputSegment segment : segments) {
                if (segment instanceof LiteralSegment(byte[] bytes)) {
                    total += bytes.length;
                } else {
                    ResolvedFile file = ((FileSegment) segment).file();
                    if (file.expectedSize() < 0) {
                        return -1L;
                    }
                    total += Base64Support.encodedLength(file.expectedSize());
                }
            }
            return total;
        }

        /**
         * 含文件片段时声明请求体不可重放。
         *
         * @return 含文件片段时返回 true
         */
        @Override
        public boolean isOneShot() {
            return oneShot;
        }

        /**
         * 写出字面量并流式编码文件片段。
         *
         * @param sink 请求体输出
         * @throws IOException 写出或读取源文件失败时抛出
         */
        @Override
        public void writeTo(@NotNull BufferedSink sink) throws IOException {
            for (OutputSegment segment : segments) {
                if (segment instanceof LiteralSegment(byte[] bytes)) {
                    sink.write(bytes);
                } else {
                    writeBase64File(((FileSegment) segment).file(), sink, context);
                }
            }
        }
    }

    /**
     * 流式读取时发现源文件实际大小超过元数据大小时使用的内部异常。
     */
    private static final class StreamingSourceSizeException extends RuntimeException {

        /** 序列化版本号。 */
        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 构造源文件大小不一致异常。
         *
         * @param message 错误消息
         */
        private StreamingSourceSizeException(String message) {
            super(message);
        }
    }
}
