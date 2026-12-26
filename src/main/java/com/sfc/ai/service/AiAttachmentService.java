package com.sfc.ai.service;

import com.sfc.ai.core.media.MediaTurnBudget;
import com.sfc.ai.model.media.MediaAttachmentRef;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.common.model.UserPrincipal;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * AI 对话附件服务：管理上传、网盘导入、会话绑定与内容读取。
 */
public interface AiAttachmentService {

    /**
     * 上传一张本地图片作为待发送附件。
     *
     * @param file 上传的图片
     * @param uid  上传者用户 ID
     * @return 附件公开元数据
     */
    MediaAttachmentVo uploadImage(MultipartFile file, Long uid);

    /**
     * 将本轮聊天请求引用的附件解析为已绑定的附件实体。
     *
     * @param refs           客户端提交的附件引用
     * @param conversationId 当前 AI 会话 ID
     * @param user           当前登录用户
     * @param budget         本轮附件限额
     * @return 按请求顺序排列的附件实体
     */
    List<AiAttachment> resolveForTurn(List<MediaAttachmentRef> refs, String conversationId,
                                      UserPrincipal user, MediaTurnBudget budget);

    /**
     * 将网盘中的一张图片复制到 AttachStorage 并加入当前会话上下文。
     *
     * @param conversationId 当前 AI 会话 ID
     * @param user           当前登录用户
     * @param budget         本轮附件限额
     * @param disk           网盘类型 public/private
     * @param path           文件所在目录
     * @param name           文件名
     * @return 已绑定当前会话的附件实体
     */
    AiAttachment importNetdiskImage(String conversationId, UserPrincipal user, MediaTurnBudget budget,
                                    String disk, String path, String name);

    /**
     * 查询归属指定 AI 会话的附件，供后续按会话清理使用。
     *
     * @param conversationId AI 会话 ID
     * @return 该会话的附件列表
     */
    List<AiAttachment> listByConversationId(String conversationId);

    /**
     * 校验当前 HTTP 请求有权读取指定附件，返回附件元数据。
     *
     * @param attachmentKey 附件 ID
     * @return 附件实体
     */
    AiAttachment requireReadableAttachment(String attachmentKey);

    /**
     * 按附件 ID 获取已存在的附件实体（内部可信调用，不做用户鉴权）。
     *
     * @param attachmentKey 附件 ID
     * @return 附件实体
     */
    AiAttachment requireAttachment(String attachmentKey);

    /**
     * 从 AttachStorage 读取附件原始字节。
     *
     * @param attachment 附件实体
     * @return 附件原始字节
     */
    byte[] readBytes(AiAttachment attachment);
}
