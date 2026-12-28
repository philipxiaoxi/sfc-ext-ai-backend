package com.sfc.ai.tool;

import com.sfc.ai.annotation.RequireMediaModality;
import com.sfc.ai.annotation.SfcTool;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.core.media.MediaToolContext;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.media.MediaToolResult;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.ai.service.AiAttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 网盘图片读取工具。
 *
 * <p>工具只对当前模型声明且适配器具备图片能力的会话开放。读取的网盘图片会先复制到
 * AttachStorage 并绑定当前会话，随后由消息装配层加入模型可见上下文。</p>
 */
@RequiredArgsConstructor
public class NetdiskImageTools {

    /** 网盘图片读取工具名称。 */
    public static final String TOOL_NAME = "read_netdisk_image";

    /** 附件服务。 */
    private final AiAttachmentService attachmentService;

    /**
     * 读取一张网盘图片并加入当前对话上下文。
     *
     * @param disk        网盘类型 public/private
     * @param path        文件所在目录路径
     * @param name        文件名
     * @param toolContext 当前工具调用上下文
     * @return 包含说明文本与媒体附件元数据的工具结果
     */
    @Tool(name = NetdiskImageTools.TOOL_NAME,
            description = "从当前登录用户可访问的公共或私人网盘读取一张图片，并把图片加入当前对话上下文供你查看。"
                    + "当用户要求你查看、描述、比较或分析网盘中的图片时使用；已经随用户消息直接附带的图片你已可见，"
                    + "无需重复读取。支持按文件内容识别的 JPEG、PNG、WebP、GIF；每轮所有显式附图和读图合计最多 4 张、"
                    + "单图不超过 10 MiB、合计不超过 20 MiB。")
    @SfcTool(media = @RequireMediaModality(MediaModality.IMAGE))
    @SuppressWarnings("unused")
    public MediaToolResult readNetdiskImage(
            @ToolParam(description = "网盘类型，'public' 表示公共网盘，'private' 表示当前用户的私人网盘") String disk,
            @ToolParam(description = "文件所在目录路径，以 '/' 开头和作为分隔符") String path,
            @ToolParam(description = "文件名（不含目录）") String name,
            ToolContext toolContext) {
        Object context = toolContext == null ? null : toolContext.getContext().get(MediaToolContext.TOOL_CONTEXT_KEY);
        if (!(context instanceof MediaToolContext mediaContext)) {
            throw new IllegalStateException("缺少图片读取工具上下文");
        }
        AiAttachment attachment = attachmentService.importNetdiskImage(
                mediaContext.getConversationId(),
                mediaContext.getUser(),
                mediaContext.getBudget(),
                disk, path, name);
        return MediaToolResult.of(
                "图片已读取并加入当前对话上下文，请结合该图片回答用户。",
                MediaAttachmentVo.from(attachment));
    }
}
