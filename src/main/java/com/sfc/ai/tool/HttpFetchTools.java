package com.sfc.ai.tool;

import com.sfc.ai.config.AiHttpProperties;
import com.sfc.ai.core.net.HttpFetchClient;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import org.jetbrains.annotations.NotNull;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * HTTP 抓取工具集。
 *
 * <p>提供两个面向 AI 的内建工具：{@code http_fetch_text} 以文本形式返回响应，
 * {@code http_fetch_to_netdisk} 将响应正文保存到网盘。两者共享同一套 HTTP 请求能力：
 * 自定义请求方法、请求头、原始文本请求体、JSON 模板请求体与查询参数，以及将网盘文件作为
 * multipart/form-data 文件部件上传或编码为 Base64 文本展开。</p>
 */
public class HttpFetchTools {

    /** 取文本工具名称 */
    private static final String TOOL_FETCH_TEXT = "http_fetch_text";

    /** 存盘工具名称 */
    private static final String TOOL_FETCH_TO_NETDISK = "http_fetch_to_netdisk";

    /** 上传源文件时默认的 multipart 文件部件字段名 */
    private static final String DEFAULT_UPLOAD_FIELD_NAME = "file";

    /** 无法从响应推导文件名时使用的兜底文件名 */
    private static final String DEFAULT_FILE_NAME = "download.bin";

    /** 原始文本请求体未指定 Content-Type 时的默认值 */
    private static final String DEFAULT_TEXT_BODY_CONTENT_TYPE = "text/plain; charset=UTF-8";

    /** Base64 文件引用标记示例。 */
    private static final String BASE64_REF_SYNTAX =
            "{{base64File:{\"disk\":\"public\",\"path\":\"/docs\",\"name\":\"a.png\"}}}";

    /** 写在 JSON 字符串值内部时的 Base64 文件引用标记（载荷双引号已按 JSON 规则转义）。 */
    private static final String BASE64_REF_SYNTAX_IN_JSON_STRING =
            "{{base64File:{\\\"disk\\\":\\\"public\\\",\\\"path\\\":\\\"/docs\\\",\\\"name\\\":\\\"a.png\\\"}}}";

    /** Base64 文件引用标记的通用使用说明。 */
    private static final String BASE64_REF_RULE = "值内可写 " + BASE64_REF_SYNTAX
            + " 引用网盘文件并在服务端展开为 Base64 字符串（不进入模型上下文）；"
            + "字面量写 \\{{base64File: 转义（位于 JSON 字符串值内时按 JSON 字符串规则转义反斜杠）。"
            + "只扫描本参数的值，不扫描 headers 和裸 URL。";

    /** Base64 编码文件部件的 Content-Type。 */
    private static final MediaType BASE64_FILE_PART_CONTENT_TYPE =
            MediaType.parse("text/plain; charset=US-ASCII");

    /** 默认上传编码方式：直接上传原始文件字节。 */
    private static final String UPLOAD_ENCODING_RAW = "raw";

    /** 上传编码方式：把源文件编码为 Base64 文本后写入文件部件。 */
    private static final String UPLOAD_ENCODING_BASE64 = "base64";

    /** 流式读取缓冲区大小 */
    private static final int STREAM_BUFFER_SIZE = 8192;

    /** 自动推导文件名的最大长度 */
    private static final int MAX_DERIVED_FILE_NAME_LENGTH = 200;

    /** 推导文件名时需要替换为下划线的非法字符（含路径分隔符与控制字符） */
    private static final Pattern UNSAFE_FILE_NAME_CHARS = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    /** 需要跟随的 HTTP 重定向状态码 */
    private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);

    /** 除 text/* 外允许按文本返回的 application 子类型 */
    private static final Set<String> TEXT_APPLICATION_SUBTYPES = Set.of(
            "json", "xml", "javascript", "x-javascript", "ecmascript", "x-www-form-urlencoded",
            "yaml", "x-yaml", "toml", "sql", "graphql", "ndjson", "x-ndjson", "csv"
    );

    /** sfc-core 网盘文件操作统一客户端（上传源读取与存盘写入均经此回调 core） */
    private final SfcCoreFileClient fileClient;

    /** 安全 HTTP 传输客户端 */
    private final HttpFetchClient httpClient;

    /** HTTP 抓取工具配置 */
    private final AiHttpProperties properties;

    /**
     * 构造 HTTP 抓取工具集。
     *
     * @param fileClient sfc-core 网盘文件操作统一客户端
     * @param httpClient 安全 HTTP 传输客户端
     * @param properties HTTP 抓取工具配置
     */
    public HttpFetchTools(SfcCoreFileClient fileClient, HttpFetchClient httpClient,
                          AiHttpProperties properties) {
        this.fileClient = fileClient;
        this.httpClient = httpClient;
        this.properties = properties;
    }

    /**
     * 发起 HTTP 请求并以文本返回响应。
     *
     * @param url             请求 URL，仅支持 http/https
     * @param method          请求方法，空值默认 GET
     * @param headers         自定义请求头，可为空
     * @param body            原始文本请求体，不解析引用标记
     * @param jsonBody        JSON 模板请求体，与 body/formFields/upload 互斥
     * @param formFields      multipart/form-data 的普通文本表单字段，可为空
     * @param queryParams     附加到 URL 的查询参数，可为空；值支持引用标记
     * @param uploadDisk      上传源文件所在网盘（public/private），可为空
     * @param uploadPath      上传源文件所在目录，可为空
     * @param uploadName      上传源文件名，可为空
     * @param uploadFieldName 上传文件部件字段名，可为空（默认 file）
     * @param uploadFileName  上传给目标服务看到的文件名，可为空（默认使用 uploadName）
     * @param uploadEncoding  文件部件编码方式：raw（默认）或 base64
     * @return 包含 status、finalUrl、contentType、body 等字段的结构化结果
     */
    @Tool(name = TOOL_FETCH_TEXT,
            description = "发起 HTTP 请求并以文本返回响应。支持自定义请求方法、请求头和原始文本请求体，"
                    + "支持 JSON 模板请求体 jsonBody（仅字符串值内展开 Base64 文件引用）、queryParams 查询参数，"
                    + "以及把网盘文件作为 multipart/form-data 的单个文件部件上传（原始字节或 Base64 文本）。"
                    + "formFields 为可选普通文本表单字段，字段值也可用 {{base64File:...}} 引用网盘文件。"
                    + "返回 JSON：{status, finalUrl, contentType, body}；未跟随的 3xx 另含 location。"
                    + "4xx/5xx 照常返回状态与正文。文本响应上限默认 8 KiB：超过上限、Content-Type 非文本或正文含 NUL 字节时"
                    + "会报错并提示改用 http_fetch_to_netdisk 保存后读取。带请求体的请求不会自动跟随重定向。"
                    + "默认仅允许公网 http/https。")
    @SuppressWarnings("unused")
    public Map<String, Object> httpFetchText(
            @ToolParam(description = "完整请求 URL，仅支持 http/https") String url,
            @ToolParam(description = "HTTP 请求方法：GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS，默认 GET",
                    required = false) String method,
            @ToolParam(description = "自定义请求头（JSON 对象，值均为字符串）。支持 Authorization/Cookie 等鉴权头，"
                    + "不会自动携带当前用户凭证；Host、Content-Length、Connection、Transfer-Encoding、"
                    + "Accept-Encoding 等协议控制头由系统管理，不能指定", required = false)
            Map<String, String> headers,
            @ToolParam(description = "原始文本请求体（UTF-8）。未指定 Content-Type 时默认 text/plain; charset=UTF-8。"
                    + "与 jsonBody、formFields/uploadName 互斥；不解析引用标记；GET/HEAD 不允许请求体",
                    required = false) String body,
            @ToolParam(description = "JSON 模板请求体字符串。与 body、formFields/upload 互斥；未指定 Content-Type 时"
                    + "使用 application/json，显式指定时必须是 application/json 或 application/*+json。"
                    + "只对 JSON 字符串值中的引用标记展开，例如 {\"image\":\"data:image/png;base64,"
                    + BASE64_REF_SYNTAX_IN_JSON_STRING + "\"}。" + BASE64_REF_RULE, required = false) String jsonBody,
            @ToolParam(description = "multipart/form-data 的普通文本表单字段（JSON 对象）。与 body 互斥；"
                    + "出现时使用 multipart 请求。字段值中的引用标记展开为普通字段的 Base64 字符串。"
                    + BASE64_REF_RULE, required = false) Map<String, String> formFields,
            @ToolParam(description = "附加到请求 URL 的查询参数（JSON 对象，值均为字符串）。原有 URL 查询参数保留，"
                    + "新参数追加并按 URL 规则编码；最终 URL 默认不得超过 8 KiB。" + BASE64_REF_RULE,
                    required = false) Map<String, String> queryParams,
            @ToolParam(description = "要作为文件部件上传的网盘源文件所在网盘：'public' 或 'private'；"
                    + "必须与 uploadPath、uploadName 同时提供", required = false) String uploadDisk,
            @ToolParam(description = "网盘源文件所在目录路径，如 '/docs'；必须与 uploadDisk、uploadName 同时提供",
                    required = false) String uploadPath,
            @ToolParam(description = "网盘源文件名（不是本地路径）；与 body 互斥，需同时提供 uploadDisk、uploadPath",
                    required = false) String uploadName,
            @ToolParam(description = "multipart 文件部件的字段名，默认 file", required = false) String uploadFieldName,
            @ToolParam(description = "上传给目标服务看到的文件名，默认使用 uploadName", required = false)
            String uploadFileName,
            @ToolParam(description = "multipart 文件部件编码方式：'raw'（默认，上传原始文件字节）或 'base64'"
                    + "（把源文件编码为 Base64 文本作为文件部件内容，Content-Type 为 text/plain; charset=US-ASCII，"
                    + "默认文件名 uploadName + '.base64'，可用 uploadFileName 覆盖）；仅在提供上传源时有效",
                    required = false) String uploadEncoding) {
        PreparedRequest prepared = prepareRequest(url, headers, body, jsonBody, formFields, queryParams,
                uploadDisk, uploadPath, uploadName, uploadFieldName, uploadFileName, uploadEncoding);
        Duration timeout = prepared.hasFileRead() ? properties.getUploadTimeout() : properties.getTextTimeout();
        try (Response response = httpClient.execute(prepared.url(), method, prepared.headers(), prepared.body(),
                prepared.hasUserBody(), timeout)) {
            return readTextResponse(response);
        }
    }

    /**
     * 发起 HTTP 请求并把响应正文保存到网盘。
     *
     * @param url             请求 URL，仅支持 http/https
     * @param method          请求方法，空值默认 GET
     * @param headers         自定义请求头，可为空
     * @param body            原始文本请求体，不解析引用标记
     * @param jsonBody        JSON 模板请求体，与 body/formFields/upload 互斥
     * @param formFields      multipart/form-data 的普通文本表单字段，可为空
     * @param queryParams     附加到 URL 的查询参数，可为空；值支持引用标记
     * @param uploadDisk      上传源文件所在网盘（public/private），可为空
     * @param uploadPath      上传源文件所在目录，可为空
     * @param uploadName      上传源文件名，可为空
     * @param uploadFieldName 上传文件部件字段名，可为空（默认 file）
     * @param uploadFileName  上传给目标服务看到的文件名，可为空（默认使用 uploadName）
     * @param uploadEncoding  文件部件编码方式：raw（默认）或 base64
     * @param disk            保存目标网盘：public 或 private
     * @param path            保存目标目录路径
     * @param name            保存文件名；省略时按 Content-Disposition、URL 末段、download.bin 推导
     * @param overwrite       目标同名文件已存在时是否覆盖，默认 false
     * @return 包含 saved、status、finalUrl、contentType、size、disk、path、name 等字段的结构化结果
     */
    @Tool(name = TOOL_FETCH_TO_NETDISK,
            description = "发起 HTTP 请求并把响应正文保存到网盘（不接入离线下载）。支持自定义请求方法、请求头和原始文本请求体，"
                    + "支持 JSON 模板请求体 jsonBody（仅字符串值内展开 Base64 文件引用）、queryParams 查询参数，"
                    + "以及把网盘文件作为 multipart/form-data 的单个文件部件上传（原始字节或 Base64 文本）。"
                    + "formFields 为可选普通文本表单字段，字段值也可用 {{base64File:...}} 引用网盘文件。"
                    + "任何 HTTP 状态只要有非空正文都会保存（包括 4xx/5xx 错误页），结果含 status 与落盘位置；空正文不写盘。"
                    + "默认不覆盖同名文件，需显式 overwrite=true；目标目录不存在会自动创建；单个响应上限默认 1 GiB。"
                    + "带请求体的请求不会自动跟随重定向。默认仅允许公网 http/https。")
    @SuppressWarnings("unused")
    public Map<String, Object> httpFetchToNetdisk(
            @ToolParam(description = "完整请求 URL，仅支持 http/https") String url,
            @ToolParam(description = "HTTP 请求方法：GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS，默认 GET",
                    required = false) String method,
            @ToolParam(description = "自定义请求头（JSON 对象，值均为字符串）。支持 Authorization/Cookie 等鉴权头，"
                    + "不会自动携带当前用户凭证；Host、Content-Length、Connection、Transfer-Encoding、"
                    + "Accept-Encoding 等协议控制头由系统管理，不能指定", required = false)
            Map<String, String> headers,
            @ToolParam(description = "原始文本请求体（UTF-8）。未指定 Content-Type 时默认 text/plain; charset=UTF-8。"
                    + "与 jsonBody、formFields/uploadName 互斥；不解析引用标记；GET/HEAD 不允许请求体",
                    required = false) String body,
            @ToolParam(description = "JSON 模板请求体字符串。与 body、formFields/upload 互斥；未指定 Content-Type 时"
                    + "使用 application/json，显式指定时必须是 application/json 或 application/*+json。"
                    + "只对 JSON 字符串值中的引用标记展开，例如 {\"image\":\"data:image/png;base64,"
                    + BASE64_REF_SYNTAX_IN_JSON_STRING + "\"}。" + BASE64_REF_RULE, required = false) String jsonBody,
            @ToolParam(description = "multipart/form-data 的普通文本表单字段（JSON 对象）。与 body 互斥；"
                    + "出现时使用 multipart 请求。字段值中的引用标记展开为普通字段的 Base64 字符串。"
                    + BASE64_REF_RULE, required = false) Map<String, String> formFields,
            @ToolParam(description = "附加到请求 URL 的查询参数（JSON 对象，值均为字符串）。原有 URL 查询参数保留，"
                    + "新参数追加并按 URL 规则编码；最终 URL 默认不得超过 8 KiB。" + BASE64_REF_RULE,
                    required = false) Map<String, String> queryParams,
            @ToolParam(description = "要作为文件部件上传的网盘源文件所在网盘：'public' 或 'private'；"
                    + "必须与 uploadPath、uploadName 同时提供", required = false) String uploadDisk,
            @ToolParam(description = "网盘源文件所在目录路径，如 '/docs'；必须与 uploadDisk、uploadName 同时提供",
                    required = false) String uploadPath,
            @ToolParam(description = "网盘源文件名（不是本地路径）；与 body 互斥，需同时提供 uploadDisk、uploadPath",
                    required = false) String uploadName,
            @ToolParam(description = "multipart 文件部件的字段名，默认 file", required = false) String uploadFieldName,
            @ToolParam(description = "上传给目标服务看到的文件名，默认使用 uploadName", required = false)
            String uploadFileName,
            @ToolParam(description = "multipart 文件部件编码方式：'raw'（默认，上传原始文件字节）或 'base64'"
                    + "（把源文件编码为 Base64 文本作为文件部件内容，Content-Type 为 text/plain; charset=US-ASCII，"
                    + "默认文件名 uploadName + '.base64'，可用 uploadFileName 覆盖）；仅在提供上传源时有效",
                    required = false) String uploadEncoding,
            @ToolParam(description = "保存目标网盘：'public' 表示公共网盘（写入需要管理员），"
                    + "'private' 表示当前用户的私人网盘") String disk,
            @ToolParam(description = "保存目标目录路径，以 '/' 开头和分隔；不存在会自动创建") String path,
            @ToolParam(description = "保存文件名；省略时依次按 Content-Disposition 文件名、URL 最后一段、"
                    + "download.bin 推导并清洗非法字符", required = false) String name,
            @ToolParam(description = "同名文件已存在时是否覆盖，默认 false（拒绝覆盖）", required = false)
            Boolean overwrite) {
        if (!SfcStringUtils.hasText(disk)) {
            throw new SfcJsonException(400, "保存目标网盘 disk 不能为空");
        }
        long targetUid = NetDiskToolUtils.resolveUidOrThrow(disk);
        if (!SfcStringUtils.hasText(path)) {
            throw new SfcJsonException(400, "保存目标目录 path 不能为空");
        }
        PreparedRequest prepared = prepareRequest(url, headers, body, jsonBody, formFields, queryParams,
                uploadDisk, uploadPath, uploadName, uploadFieldName, uploadFileName, uploadEncoding);
        Duration timeout = prepared.hasFileRead()
                ? properties.getUploadTimeout().plus(properties.getDownloadTimeout())
                : properties.getDownloadTimeout();
        try (Response response = httpClient.execute(prepared.url(), method, prepared.headers(), prepared.body(),
                prepared.hasUserBody(), timeout)) {
            return saveResponse(response, targetUid, disk, path, name, Boolean.TRUE.equals(overwrite));
        }
    }

    /**
     * 校验并装配两个工具共享的 URL 查询参数、请求体、请求头与上传参数。
     *
     * @param rawUrl          原始请求 URL
     * @param headers         自定义请求头，可为空
     * @param body            原始文本请求体，可为空
     * @param jsonBody        JSON 模板请求体，可为空
     * @param formFields      multipart 普通文本表单字段，可为空
     * @param queryParams     附加查询参数，可为空
     * @param uploadDisk      上传源网盘，可为空
     * @param uploadPath      上传源目录，可为空
     * @param uploadName      上传源文件名，可为空
     * @param uploadFieldName 文件部件字段名，可为空
     * @param uploadFileName  上传文件名，可为空
     * @param uploadEncoding  文件部件编码方式，可为空（默认 raw）
     * @return 装配好的请求信息
     */
    private PreparedRequest prepareRequest(String rawUrl, Map<String, String> headers, String body,
                                           String jsonBody, Map<String, String> formFields,
                                           Map<String, String> queryParams,
                                           String uploadDisk, String uploadPath, String uploadName,
                                           String uploadFieldName, String uploadFileName,
                                           String uploadEncoding) {
        boolean uploadRequested = SfcStringUtils.hasText(uploadDisk)
                || SfcStringUtils.hasText(uploadPath)
                || SfcStringUtils.hasText(uploadName)
                || SfcStringUtils.hasText(uploadFieldName)
                || SfcStringUtils.hasText(uploadFileName)
                || SfcStringUtils.hasText(uploadEncoding);
        boolean hasUpload = SfcStringUtils.hasText(uploadName);
        if (uploadRequested && !(hasUpload && SfcStringUtils.hasText(uploadDisk)
                && SfcStringUtils.hasText(uploadPath))) {
            throw new SfcJsonException(400,
                    "指定网盘上传源文件必须同时提供 uploadDisk、uploadPath 和 uploadName");
        }
        String normalizedUploadEncoding = SfcStringUtils.hasText(uploadEncoding)
                ? uploadEncoding.trim().toLowerCase(Locale.ROOT) : UPLOAD_ENCODING_RAW;
        if (!UPLOAD_ENCODING_RAW.equals(normalizedUploadEncoding)
                && !UPLOAD_ENCODING_BASE64.equals(normalizedUploadEncoding)) {
            throw new SfcJsonException(400, "uploadEncoding 仅支持 raw 或 base64: " + uploadEncoding);
        }
        boolean uploadAsBase64 = UPLOAD_ENCODING_BASE64.equals(normalizedUploadEncoding);
        boolean hasFormFields = formFields != null && !formFields.isEmpty();
        boolean hasJsonBody = jsonBody != null;
        boolean multipart = hasUpload || hasFormFields;
        if (hasJsonBody && !SfcStringUtils.hasText(jsonBody)) {
            throw new SfcJsonException(400, "jsonBody 不能为空");
        }
        if (body != null && hasJsonBody) {
            throw new SfcJsonException(400, "原始文本 body 与 JSON 模板 jsonBody 不能同时使用");
        }
        if (body != null && multipart) {
            throw new SfcJsonException(400,
                    "原始文本 body 与 multipart（formFields/uploadName）不能同时使用");
        }
        if (hasJsonBody && multipart) {
            throw new SfcJsonException(400,
                    "JSON 模板 jsonBody 与 multipart（formFields/uploadName）不能同时使用");
        }
        if (multipart && hasContentTypeHeader(headers)) {
            throw new SfcJsonException(400,
                    "multipart 请求的 Content-Type 由工具自动生成，请不要在 headers 中指定");
        }
        MediaType jsonMediaType = null;
        if (hasJsonBody) {
            String contentTypeHeader = findContentTypeHeader(headers);
            if (contentTypeHeader == null) {
                jsonMediaType = MediaType.parse("application/json");
            } else {
                MediaType parsed = MediaType.parse(contentTypeHeader);
                if (parsed == null || !isJsonMediaType(parsed)) {
                    throw new SfcJsonException(400,
                            "jsonBody 仅支持 JSON 类型的 Content-Type（application/json 或 application/*+json）: "
                                    + contentTypeHeader);
                }
                jsonMediaType = parsed;
            }
        }

        long maxSourceBytes = properties.getUploadMaxBytes();
        Base64ReferenceSupport.Context referenceContext =
                new Base64ReferenceSupport.Context(fileClient, maxSourceBytes);
        QueryBuildResult queryResult = buildUrlWithQueryParams(rawUrl, queryParams, referenceContext);
        boolean hasFileRead = queryResult.hasFileReferences();

        Base64ReferenceSupport.ResolvedFile uploadSource = null;
        String fileFieldName = null;
        String fileNameForPart = null;
        if (hasUpload) {
            uploadSource = referenceContext.resolveAndReserve(uploadDisk, uploadPath, uploadName);
            hasFileRead = true;
            fileFieldName = SfcStringUtils.hasText(uploadFieldName)
                    ? uploadFieldName.trim() : DEFAULT_UPLOAD_FIELD_NAME;
            if (fileFieldName.indexOf('\r') >= 0 || fileFieldName.indexOf('\n') >= 0) {
                throw new SfcJsonException(400, "uploadFieldName 不能包含换行符");
            }
            String requestedPartName = SfcStringUtils.hasText(uploadFileName)
                    ? uploadFileName.trim()
                    : uploadAsBase64 ? uploadName + ".base64" : uploadName;
            fileNameForPart = sanitizeMultipartFileName(requestedPartName, uploadName);
        }

        if (multipart) {
            MultipartBody.Builder builder = new MultipartBody.Builder().setType(MultipartBody.FORM);
            if (formFields != null) {
                for (Map.Entry<String, String> field : formFields.entrySet()) {
                    if (!SfcStringUtils.hasText(field.getKey())) {
                        throw new SfcJsonException(400, "formFields 的字段名不能为空");
                    }
                    if (field.getValue() == null) {
                        throw new SfcJsonException(400, "formFields 字段 " + field.getKey() + " 的值不能为空");
                    }
                    List<Base64ReferenceSupport.TextPart> parts =
                            Base64ReferenceSupport.parseText(field.getValue(), referenceContext);
                    if (Base64ReferenceSupport.hasFileParts(parts)) {
                        hasFileRead = true;
                        RequestBody fieldBody = Base64ReferenceSupport.segmentedBody(null, parts,
                                referenceContext);
                        builder.addFormDataPart(field.getKey(), null, fieldBody);
                    } else {
                        builder.addFormDataPart(field.getKey(), literalText(parts));
                    }
                }
            }
            if (uploadSource != null) {
                RequestBody uploadBody = uploadAsBase64
                        ? Base64ReferenceSupport.segmentedBody(BASE64_FILE_PART_CONTENT_TYPE,
                        List.of(new Base64ReferenceSupport.FilePart(uploadSource)), referenceContext)
                        : new RawNetdiskFileRequestBody(uploadSource, referenceContext);
                builder.addFormDataPart(fileFieldName, fileNameForPart, uploadBody);
            }
            return new PreparedRequest(queryResult.url(), builder.build(), headers, true, hasFileRead);
        }
        if (hasJsonBody) {
            Base64ReferenceSupport.JsonTemplateBody jsonTemplateBody =
                    Base64ReferenceSupport.buildJsonTemplateBody(jsonBody, jsonMediaType, referenceContext);
            hasFileRead = hasFileRead || jsonTemplateBody.hasFileReferences();
            return new PreparedRequest(queryResult.url(), jsonTemplateBody.body(), headers, true, hasFileRead);
        }
        if (body != null) {
            MediaType defaultContentType = hasContentTypeHeader(headers)
                    ? null : MediaType.parse(DEFAULT_TEXT_BODY_CONTENT_TYPE);
            return new PreparedRequest(
                    queryResult.url(), RequestBody.create(body, defaultContentType), headers, true, hasFileRead);
        }
        return new PreparedRequest(queryResult.url(), null, headers, false, hasFileRead);
    }

    /**
     * 构造附带 queryParams 的最终 URL；没有 queryParams 时原样返回输入 URL。
     *
     * @param rawUrl      原始 URL
     * @param queryParams 查询参数，可为 null 或空
     * @param context     单次请求的引用上下文
     * @return 最终 URL 及 query 中是否包含文件引用
     */
    private QueryBuildResult buildUrlWithQueryParams(String rawUrl, Map<String, String> queryParams,
                                                     Base64ReferenceSupport.Context context) {
        if (queryParams == null || queryParams.isEmpty()) {
            return new QueryBuildResult(rawUrl, false);
        }
        if (!SfcStringUtils.hasText(rawUrl)) {
            throw new SfcJsonException(400, "请求 URL 不能为空");
        }
        HttpUrl parsed = HttpUrl.parse(rawUrl.trim());
        if (parsed == null || (!"http".equals(parsed.scheme()) && !"https".equals(parsed.scheme()))) {
            throw new SfcJsonException(400, "无效的请求 URL，仅支持 http/https: " + rawUrl);
        }
        long limit = Math.max(0L, properties.getQueryMaxUrlBytes());
        HttpUrl.Builder builder = parsed.newBuilder();
        boolean hasFileReferences = false;
        for (Map.Entry<String, String> entry : queryParams.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (!SfcStringUtils.hasText(name)) {
                throw new SfcJsonException(400, "queryParams 的参数名不能为空");
            }
            if (value == null) {
                throw new SfcJsonException(400, "queryParams 参数 " + name + " 的值不能为空");
            }
            List<Base64ReferenceSupport.TextPart> parts = Base64ReferenceSupport.parseText(value, context);
            if (Base64ReferenceSupport.hasFileParts(parts)) {
                hasFileReferences = true;
            }
            String expanded = Base64ReferenceSupport.materializeText(parts, context, limit,
                    "queryParams 参数 " + name + " 的引用展开结果");
            builder.addQueryParameter(name, expanded);
        }
        HttpUrl result = builder.build();
        if (result.toString().length() > limit) {
            throw new SfcJsonException(413, "使用 queryParams 构造的最终 URL 长度 "
                    + result.toString().length() + " 字节超过上限 " + limit + " 字节");
        }
        return new QueryBuildResult(result.toString(), hasFileReferences);
    }

    /**
     * 拼接片段中的普通文本；调用前需确认不含文件片段。
     *
     * @param parts 文本与文件片段列表
     * @return 普通文本
     */
    private String literalText(List<Base64ReferenceSupport.TextPart> parts) {
        StringBuilder builder = new StringBuilder();
        for (Base64ReferenceSupport.TextPart part : parts) {
            if (part instanceof Base64ReferenceSupport.LiteralPart(String text)) {
                builder.append(text);
            } else {
                throw new IllegalStateException("含文件引用的片段不能按纯文本拼接");
            }
        }
        return builder.toString();
    }

    /**
     * 判断媒体类型是否为 JSON（application/json 或 application/*+json）。
     *
     * @param mediaType 已解析的媒体类型
     * @return 是 JSON 媒体类型时返回 true
     */
    private boolean isJsonMediaType(MediaType mediaType) {
        if (!"application".equalsIgnoreCase(mediaType.type())) {
            return false;
        }
        String subtype = mediaType.subtype().toLowerCase(Locale.ROOT);
        return "json".equals(subtype) || subtype.endsWith("+json");
    }

    /**
     * 按大小写不敏感方式查找第一个 Content-Type 请求头的值。
     *
     * @param headers 请求头 Map，可为 null
     * @return 请求头值；不存在时返回 null
     */
    private String findContentTypeHeader(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if ("Content-Type".equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 解析并读取文本模式的响应。
     *
     * @param response 最终响应
     * @return 结构化文本结果
     */
    private Map<String, Object> readTextResponse(Response response) {
        String contentType = response.header("Content-Type");
        MediaType mediaType = contentType == null ? null : MediaType.parse(contentType);
        if (contentType != null && (mediaType == null || !isTextualMediaType(mediaType))) {
            throw textBlockedException("响应的 Content-Type 不是可返回的文本（" + contentType + "）");
        }
        byte[] bytes = hasResponseBody(response) ? readTextBytes(response.body()) : new byte[0];
        if (containsNullByte(bytes)) {
            throw textBlockedException("响应正文包含 NUL 字节，不是可返回的文本");
        }
        Charset charset = resolveCharset(mediaType);
        Map<String, Object> result = baseResult(response, contentType);
        result.put("body", new String(bytes, charset));
        return result;
    }

    /**
     * 读取文本模式响应体，超过字节上限立即中止。
     *
     * @param responseBody 响应体，可为 null
     * @return 响应体字节
     */
    private byte[] readTextBytes(ResponseBody responseBody) {
        if (responseBody == null) {
            return new byte[0];
        }
        long maxBytes = properties.getTextMaxBytes();
        if (responseBody.contentLength() > maxBytes) {
            throw textTooLargeException(maxBytes);
        }
        try (InputStream input = responseBody.byteStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long total = 0L;
            int length;
            while ((length = input.read(buffer)) != -1) {
                total += length;
                if (total > maxBytes) {
                    throw textTooLargeException(maxBytes);
                }
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        } catch (IOException e) {
            throw new SfcJsonException(502, "读取 HTTP 响应失败: " + messageOf(e));
        }
    }

    /**
     * 判断 Content-Type 是否属于可以按文本返回的媒体类型。
     *
     * @param mediaType 已解析的媒体类型
     * @return 可返回文本时返回 true
     */
    private boolean isTextualMediaType(MediaType mediaType) {
        String type = mediaType.type().toLowerCase(Locale.ROOT);
        String subtype = mediaType.subtype().toLowerCase(Locale.ROOT);
        if ("text".equals(type)) {
            return true;
        }
        if (!"application".equals(type)) {
            return false;
        }
        return TEXT_APPLICATION_SUBTYPES.contains(subtype)
                || subtype.endsWith("+json")
                || subtype.endsWith("+xml");
    }

    /**
     * 按 Content-Type 的 charset 解析字符集，缺失或不受支持时回退为 UTF-8。
     *
     * @param mediaType 媒体类型，可为 null
     * @return 字符集
     */
    private Charset resolveCharset(MediaType mediaType) {
        if (mediaType == null) {
            return StandardCharsets.UTF_8;
        }
        try {
            return mediaType.charset(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * 判断字节数组中是否包含 NUL 字节。
     *
     * @param bytes 待检测字节
     * @return 包含 NUL 字节时返回 true
     */
    private boolean containsNullByte(byte[] bytes) {
        for (byte value : bytes) {
            if (value == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把响应正文完整下载到本地临时文件，完整成功后再上传到网盘。
     *
     * @param response        最终响应
     * @param targetUid       目标网盘所属用户 ID
     * @param disk            目标网盘类型，用于结果展示
     * @param path            目标目录路径
     * @param requestedName   调用方指定的文件名；可为空
     * @param overwrite       是否允许覆盖同名文件
     * @return 结构化存盘结果
     */
    private Map<String, Object> saveResponse(Response response, long targetUid, String disk,
                                             String path, String requestedName, boolean overwrite) {
        String contentType = response.header("Content-Type");
        String fileName = resolveTargetFileName(requestedName, response);
        ResponseBody responseBody = response.body();
        if (responseBody == null || !hasResponseBody(response) || responseBody.contentLength() == 0L) {
            return noBodySaveResult(response, contentType, disk, path, fileName);
        }
        if (!overwrite && targetExists(targetUid, disk, path, fileName)) {
            throw new SfcJsonException(409, "目标文件已存在: " + disk + ":" + path + "/" + fileName
                    + "；如需覆盖请显式传 overwrite=true");
        }
        long maxBytes = properties.getDownloadMaxBytes();
        if (responseBody.contentLength() > maxBytes) {
            throw new SfcJsonException(413, "响应正文超过存盘大小上限 " + maxBytes + " 字节，已中止且未写入网盘");
        }

        Path tempFile = null;
        try {
            tempFile = createTempFile();
            long size = downloadResponseToTemp(responseBody, tempFile, maxBytes);
            if (size == 0L) {
                return noBodySaveResult(response, contentType, disk, path, fileName);
            }
            fileClient.upload(new FileSystemResource(tempFile), targetUid, path, fileName, null)
                    .getDataOrThrow();
            Map<String, Object> result = baseResult(response, contentType);
            result.put("saved", true);
            result.put("size", size);
            result.put("disk", disk);
            result.put("path", path);
            result.put("name", fileName);
            return result;
        } catch (IOException e) {
            throw new SfcJsonException(502, "读取或写入 HTTP 响应失败: " + messageOf(e));
        } finally {
            deleteQuietly(tempFile);
        }
    }

    /**
     * 将响应体流式写入临时文件并限制最大字节数。
     *
     * @param responseBody 响应体
     * @param tempFile     目标临时文件
     * @param maxBytes     最大允许字节数
     * @return 写入字节数
     * @throws IOException 读取或写入失败时抛出
     */
    private long downloadResponseToTemp(ResponseBody responseBody, Path tempFile, long maxBytes)
            throws IOException {
        long total = 0L;
        try (InputStream input = responseBody.byteStream();
             OutputStream output = Files.newOutputStream(tempFile)) {
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            int length;
            while ((length = input.read(buffer)) != -1) {
                total += length;
                if (total > maxBytes) {
                    throw new SfcJsonException(413,
                            "响应正文超过存盘大小上限 " + maxBytes + " 字节，已中止且未写入网盘");
                }
                output.write(buffer, 0, length);
            }
        }
        return total;
    }

    /**
     * 构造空正文时不写盘的结构化结果。
     *
     * @param response    最终响应
     * @param contentType 响应 Content-Type
     * @param disk        目标网盘
     * @param path        目标目录
     * @param fileName    解析出的目标文件名
     * @return 结构化结果
     */
    private Map<String, Object> noBodySaveResult(Response response, String contentType,
                                                 String disk, String path, String fileName) {
        Map<String, Object> result = baseResult(response, contentType);
        result.put("saved", false);
        result.put("disk", disk);
        result.put("path", path);
        result.put("name", fileName);
        result.put("message", "响应没有可保存的正文，未写入网盘");
        return result;
    }

    /**
     * 解析存盘目标文件名：显式 name 优先，否则依次从 Content-Disposition、URL 末段与兜底名推导。
     *
     * @param requestedName 调用方指定的文件名，可为空
     * @param response      最终响应
     * @return 目标文件名
     */
    private String resolveTargetFileName(String requestedName, Response response) {
        if (SfcStringUtils.hasText(requestedName)) {
            String trimmed = requestedName.trim();
            if (trimmed.indexOf('/') >= 0 || trimmed.indexOf('\\') >= 0
                    || ".".equals(trimmed) || "..".equals(trimmed)) {
                throw new SfcJsonException(400, "保存文件名 name 非法（不能包含路径分隔符或为 . / ..）: "
                        + requestedName);
            }
            return trimmed;
        }
        String contentDisposition = response.header("Content-Disposition");
        if (SfcStringUtils.hasText(contentDisposition)) {
            try {
                String filename = ContentDisposition.parse(contentDisposition).getFilename();
                if (SfcStringUtils.hasText(filename)) {
                    return sanitizeDerivedFileName(filename);
                }
            } catch (RuntimeException ignored) {
                // 响应头不符合规范时继续从 URL 推导文件名
            }
        }
        HttpUrl url = response.request().url();
        List<String> segments = url.pathSegments();
        for (int i = segments.size() - 1; i >= 0; i--) {
            String segment = segments.get(i);
            if (SfcStringUtils.hasText(segment)) {
                return sanitizeDerivedFileName(segment);
            }
        }
        return DEFAULT_FILE_NAME;
    }

    /**
     * 清洗自动推导出的文件名，替换非法字符并限制长度。
     *
     * @param rawName 原始推导名
     * @return 清洗后的文件名
     */
    private String sanitizeDerivedFileName(String rawName) {
        String cleaned = UNSAFE_FILE_NAME_CHARS.matcher(rawName).replaceAll("_").trim();
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty()) {
            return DEFAULT_FILE_NAME;
        }
        if (cleaned.length() > MAX_DERIVED_FILE_NAME_LENGTH) {
            int dot = cleaned.lastIndexOf('.');
            String extension = dot > 0 && cleaned.length() - dot <= 20 ? cleaned.substring(dot) : "";
            cleaned = cleaned.substring(0, MAX_DERIVED_FILE_NAME_LENGTH - extension.length()) + extension;
        }
        return cleaned;
    }

    /**
     * 清洗 multipart 文件部件使用的文件名，避免换行注入。
     *
     * @param requestedName 期望文件名
     * @param fallbackName  兜底文件名
     * @return 清洗后的文件名
     */
    private String sanitizeMultipartFileName(String requestedName, String fallbackName) {
        String value = SfcStringUtils.hasText(requestedName) ? requestedName.trim() : fallbackName;
        value = value.replace('\r', '_').replace('\n', '_');
        return SfcStringUtils.hasText(value) ? value : DEFAULT_FILE_NAME;
    }

    /**
     * 判断目标目录下是否已存在同名文件或目录。
     *
     * @param uid  目标网盘所属用户 ID
     * @param disk 目标网盘类型，仅用于错误提示
     * @param path 目标目录
     * @param name 目标文件名
     * @return 存在时返回 true
     */
    private boolean targetExists(long uid, String disk, String path, String name) {
        return NetDiskToolUtils.findEntry(fileClient, uid, disk, path, name) != null;
    }

    /**
     * 在配置的临时目录（默认 java.io.tmpdir）中创建存盘临时文件。
     *
     * @return 临时文件路径
     * @throws IOException 目录或临时文件创建失败时抛出
     */
    private Path createTempFile() throws IOException {
        String configured = properties.getTempDir();
        Path directory = SfcStringUtils.hasText(configured)
                ? Path.of(configured.trim())
                : Path.of(System.getProperty("java.io.tmpdir"));
        Files.createDirectories(directory);
        return Files.createTempFile(directory, "sfc-ai-http-", ".tmp");
    }

    /**
     * 构造响应基础元数据结果。
     *
     * @param response    最终响应
     * @param contentType 响应 Content-Type，可为 null
     * @return 含 status、finalUrl、contentType 及未跟随 3xx 时 location 的结果
     */
    private Map<String, Object> baseResult(Response response, String contentType) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", response.code());
        result.put("finalUrl", response.request().url().toString());
        result.put("contentType", contentType);
        if (REDIRECT_STATUSES.contains(response.code())) {
            String location = response.header("Location");
            if (location != null) {
                result.put("location", location);
            }
        }
        return result;
    }

    /**
     * 判断该响应按 HTTP 语义是否可能带有正文（排除 HEAD 与无正文状态码）。
     *
     * @param response 最终响应
     * @return 可能带正文时返回 true
     */
    private boolean hasResponseBody(Response response) {
        if ("HEAD".equalsIgnoreCase(response.request().method())) {
            return false;
        }
        int code = response.code();
        return code >= 200 && code != 204 && code != 205 && code != 304;
    }

    /**
     * 判断请求头中是否已指定 Content-Type（大小写不敏感）。
     *
     * @param headers 请求头 Map，可为 null
     * @return 存在时返回 true
     */
    private boolean hasContentTypeHeader(Map<String, String> headers) {
        if (headers == null) {
            return false;
        }
        for (String name : headers.keySet()) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 构造文本响应超过上限的异常，引导调用存盘工具。
     *
     * @param maxBytes 文本上限字节数
     * @return 业务异常
     */
    private SfcJsonException textTooLargeException(long maxBytes) {
        return textBlockedException("响应正文超过文本返回上限（" + maxBytes
                + " 字节），已阻断返回");
    }

    /**
     * 构造文本响应不可返回的异常，引导调用存盘工具。
     *
     * @param reason 具体原因
     * @return 业务异常
     */
    private SfcJsonException textBlockedException(String reason) {
        return new SfcJsonException(400, reason + "。请改用 " + TOOL_FETCH_TO_NETDISK
                + " 工具把响应保存到网盘后再读取。");
    }

    /**
     * 删除临时文件；删除失败只记录告警，不影响主流程。
     *
     * @param tempFile 临时文件路径，可为 null
     */
    private void deleteQuietly(Path tempFile) {
        if (tempFile == null) {
            return;
        }
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响工具结果
        }
    }

    /**
     * 获取异常的非空消息文本。
     *
     * @param throwable 异常
     * @return 消息或异常类名
     */
    private String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    /**
     * 共享请求装配结果。
     *
     * @param url         最终请求 URL（已合并 queryParams）
     * @param body        已构造的 OkHttp 请求体，可为 null
     * @param headers     调用方自定义请求头，可为 null
     * @param hasUserBody 是否显式携带调用方请求体（包括空的原始 body 与 multipart）
     * @param hasFileRead 是否需要读取网盘源文件（上传源、查询参数引用、表单引用或 JSON 引用）
     */
    private record PreparedRequest(String url, RequestBody body, Map<String, String> headers,
                                   boolean hasUserBody, boolean hasFileRead) {
    }

    /**
     * 构造完成后的查询字符串 URL。
     *
     * @param url                最终请求 URL
     * @param hasFileReferences  查询参数中是否包含文件引用
     */
    private record QueryBuildResult(String url, boolean hasFileReferences) {
    }

    /**
     * 以流式方式从 sfc-core 下载网盘源文件并写入 multipart 文件部件。
     */
    private static final class RawNetdiskFileRequestBody extends RequestBody {

        /** 文件部件内容类型 */
        private static final MediaType CONTENT_TYPE = MediaType.parse("application/octet-stream");

        /** 已解析的网盘源文件。 */
        private final Base64ReferenceSupport.ResolvedFile file;

        /** 单次请求的引用上下文。 */
        private final Base64ReferenceSupport.Context context;

        /**
         * 构造网盘源文件请求体。
         *
         * @param file    已解析的网盘源文件
         * @param context 单次请求的引用上下文
         */
        private RawNetdiskFileRequestBody(Base64ReferenceSupport.ResolvedFile file,
                                          Base64ReferenceSupport.Context context) {
            this.file = file;
            this.context = context;
        }

        /**
         * 获取文件部件的内容类型。
         *
         * @return application/octet-stream
         */
        @Override
        public MediaType contentType() {
            return CONTENT_TYPE;
        }

        /**
         * 获取源文件长度，用于生成 Content-Length。
         *
         * @return 预期字节数；未知时为 -1
         */
        @Override
        public long contentLength() {
            return file.expectedSize();
        }

        /**
         * 声明该请求体不可重放。
         *
         * @return 恒为 true
         */
        @Override
        public boolean isOneShot() {
            return true;
        }

        /**
         * 从 sfc-core 流式读取源文件并写入请求输出。
         *
         * @param sink 请求输出缓冲
         * @throws IOException 源文件读取失败、超过上限或中断时抛出
         */
        @Override
        public void writeTo(@NotNull BufferedSink sink) throws IOException {
            Base64ReferenceSupport.writeRawFile(file, sink, context);
        }
    }
}
