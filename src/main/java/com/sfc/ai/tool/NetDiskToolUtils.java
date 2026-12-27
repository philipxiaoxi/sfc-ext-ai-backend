package com.sfc.ai.tool;

import com.sfc.ai.constant.NetdiskType;
import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.cloud.exception.SfcRemoteApiException;
import com.sfc.cloud.model.SfcFileInfo;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import org.springframework.core.io.Resource;

import java.io.InputStream;
import java.util.List;
import java.util.Objects;

/**
 * 网盘工具方法集合，提供公共/私人网盘的UID解析、文件类型校验等复用逻辑，
 * 供 {@link NetDiskTools} 和 {@link TextSearchTools} 等工具类共享。
 */
public final class NetDiskToolUtils {

    private NetDiskToolUtils() {
    }

    /**
     * 将网盘类型字符串解析为用户 ID。
     *
     * @param disk 网盘类型，取值见 {@link NetdiskType#getValue()}：
     *             {@link NetdiskType#PUBLIC} 表示公共网盘，
     *             {@link NetdiskType#PRIVATE} 表示当前用户的私人网盘
     * @return 对应的用户 ID；公共网盘返回 {@link SfcUserConstants#PUBLIC_USER_ID}
     * @throws IllegalArgumentException 当 disk 参数无效或 private 模式下未获取到用户上下文时抛出
     */
    public static long resolveUid(String disk) {
        NetdiskType diskType = NetdiskType.findByValue(disk)
                .orElseThrow(() -> new IllegalArgumentException("disk 参数必须为 'public' 或 'private'"));
        return switch (diskType) {
            case PUBLIC -> SfcUserConstants.PUBLIC_USER_ID;
            case PRIVATE -> {
                Long uid = SfcCurrentUserSupport.getCurrentUid();
                if (uid == null) {
                    throw new IllegalArgumentException("private 模式需要用户登录");
                }
                yield uid;
            }
        };
    }

    /**
     * 解析网盘类型为 UID，并将参数错误转换为业务异常。
     *
     * @param disk 网盘类型，取值见 {@link NetdiskType#getValue()}：
     *             {@link NetdiskType#PUBLIC} 表示公共网盘，
     *             {@link NetdiskType#PRIVATE} 表示当前用户的私人网盘；允许首尾空白
     * @return 对应的用户 ID
     * @throws SfcJsonException 网盘类型非法或 private 模式没有登录用户上下文时抛出
     */
    public static long resolveUidOrThrow(String disk) {
        if (!SfcStringUtils.hasText(disk)) {
            throw new SfcJsonException(400, "disk 不能为空");
        }
        try {
            return resolveUid(disk.trim());
        } catch (IllegalArgumentException e) {
            throw new SfcJsonException(400, e.getMessage());
        }
    }

    /**
     * 校验单个文件名不含路径分隔符、换行符，且不是 {@code .} 或 {@code ..}。
     *
     * @param name  待校验的文件名
     * @param label 错误提示中使用的参数名
     * @throws SfcJsonException 文件名为空或包含非法路径字符时抛出
     */
    public static void validateSingleFileName(String name, String label) {
        if (!SfcStringUtils.hasText(name)) {
            throw new SfcJsonException(400, label + " 不能为空");
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0
                || ".".equals(name) || "..".equals(name)) {
            throw new SfcJsonException(400, label + " 非法：必须是不含路径分隔符或换行符的单个文件名: " + name);
        }
    }

    /**
     * 在网盘目录中查找指定名称的文件或目录条目。
     *
     * @param fileClient sfc-core 网盘文件客户端
     * @param uid        目录所属用户 ID，公共网盘为 0
     * @param disk       网盘类型，取值见 {@link NetdiskType#getValue()}，仅用于错误提示
     * @param path       目录路径
     * @param name       条目名称（不含路径）
     * @return 匹配的条目；目录不存在或其中没有同名条目时返回 null
     * @throws SfcJsonException 参数非法、权限不足或远程列举失败时抛出
     */
    public static SfcFileInfo findEntry(SfcCoreFileClient fileClient, long uid,
                                        String disk, String path, String name) {
        if (!SfcStringUtils.hasText(path)) {
            throw new SfcJsonException(400, "目录路径 path 不能为空");
        }
        validateSingleFileName(name, "name");
        List<SfcFileInfo> entries;
        try {
            entries = fileClient.list(uid, path).getDataOrThrow();
        } catch (SfcRemoteApiException e) {
            if (e.isNotFound()) {
                return null;
            }
            int status = e.isForbidden() ? 403 : e.isBadRequest() ? e.getHttpStatus() : 502;
            throw new SfcJsonException(status, "读取网盘目录失败(" + disk + ":" + path + "): " + remoteMessage(e));
        } catch (RuntimeException e) {
            throw new SfcJsonException(502, "读取网盘目录失败(" + disk + ":" + path + "): " + messageOf(e));
        }
        if (entries == null) {
            return null;
        }
        for (SfcFileInfo entry : entries) {
            if (Objects.equals(name, entry.getName())) {
                return entry;
            }
        }
        return null;
    }

    /**
     * 在网盘目录中查找必需的文件，并确认匹配条目是文件而不是目录。
     *
     * @param fileClient sfc-core 网盘文件客户端
     * @param uid        文件所属用户 ID，公共网盘为 0
     * @param disk       网盘类型，取值见 {@link NetdiskType#getValue()}，仅用于错误提示
     * @param path       文件所在目录路径
     * @param name       文件名（不含路径）
     * @return 匹配的文件信息
     * @throws SfcJsonException 文件不存在、匹配条目是目录、权限不足或远程列举失败时抛出
     */
    public static SfcFileInfo requireFile(SfcCoreFileClient fileClient, long uid,
                                          String disk, String path, String name) {
        SfcFileInfo entry = findEntry(fileClient, uid, disk, path, name);
        String fullPath = SfcStringUtils.appendPath(path, name);
        if (entry == null) {
            throw new SfcJsonException(404, "网盘文件不存在: " + disk + ":" + fullPath);
        }
        if (!entry.isFile()) {
            throw new SfcJsonException(400, "网盘路径不是文件（可能是目录）: " + disk + ":" + fullPath);
        }
        return entry;
    }

    /**
     * 校验文件是否为纯文本文件。通过读取文件头部字节检测是否存在 NUL 字节来判断。
     * 若资源为 null 则跳过校验（可能为新建文件）。
     *
     * @param resource    文件资源，可为 null
     * @param displayPath 用于错误提示的文件路径
     * @throws IllegalArgumentException 当文件不是纯文本文件时抛出
     */
    public static void validateTextFile(Resource resource, String displayPath) {
        if (resource == null) {
            return;
        }
        try (InputStream is = resource.getInputStream()) {
            byte[] buffer = new byte[8192];
            int bytesRead = is.read(buffer);
            if (bytesRead > 0 && containsNullByte(buffer, bytesRead)) {
                throw new IllegalArgumentException("不是纯文本文件: " + displayPath);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("验证文件类型失败", e);
        }
    }

    /**
     * 检查字节数组中是否包含 NUL（0x00）字节，用于判断是否为二进制数据
     *
     * @param data 字节数组
     * @param len  有效字节长度
     * @return 若包含 NUL 字节返回 true，否则返回 false
     */
    public static boolean containsNullByte(byte[] data, int len) {
        for (int i = 0; i < len; i++) {
            if (data[i] == 0x00) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从异常 cause 链中查找 sfc-core 远程业务异常。
     *
     * @param throwable 异常
     * @return 查找到的远程业务异常；cause 链中没有时返回 null
     */
    public static SfcRemoteApiException findRemoteApiException(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SfcRemoteApiException remoteApiException) {
                return remoteApiException;
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return null;
    }

    /**
     * 将远程异常转换为非空消息文本。
     *
     * @param exception 远程调用异常
     * @return 异常中的 core 消息或完整异常消息
     */
    private static String remoteMessage(SfcRemoteApiException exception) {
        String msg = exception.getMsg();
        return SfcStringUtils.hasText(msg) ? msg : exception.getMessage();
    }

    /**
     * 获取异常的非空消息文本。
     *
     * @param throwable 异常
     * @return 消息或异常类名
     */
    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return SfcStringUtils.hasText(message) ? message : throwable.getClass().getSimpleName();
    }
}
