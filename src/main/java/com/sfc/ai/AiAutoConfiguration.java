package com.sfc.ai;

import com.sfc.ai.config.AiMcpProperties;
import com.sfc.ai.config.AiAttachmentProperties;
import com.sfc.ai.config.AiBase64Properties;
import com.sfc.ai.config.AiLlmProperties;
import com.sfc.ai.config.AiHttpProperties;
import com.sfc.ai.config.AiWebSocketConfig;
import com.sfc.ai.controller.*;
import com.sfc.ai.core.AgentExecutorFactory;
import com.sfc.ai.core.ChatClientService;
import com.sfc.ai.core.ChatRunner;
import com.sfc.ai.core.ConversationTitleGenerator;
import com.sfc.ai.core.LlmResolver;
import com.sfc.ai.core.adapter.DeepSeekChatAdapter;
import com.sfc.ai.core.adapter.LlmChatAdapterRegistry;
import com.sfc.ai.core.adapter.OpenAiChatAdapter;
import com.sfc.ai.core.mcp.McpClientManager;
import com.sfc.ai.core.mcp.McpSecurityValidator;
import com.sfc.ai.core.net.HttpFetchClient;
import com.sfc.ai.core.llm.LlmModelDiscoveryService;
import com.sfc.ai.core.llm.LlmModelListClient;
import com.sfc.ai.core.llm.LlmModelMetadataCacheService;
import com.sfc.ai.core.llm.OpenRouterModelMetadataClient;
import com.sfc.ai.core.media.ImageMediaInputPolicy;
import com.sfc.ai.core.media.MediaCapabilitySupport;
import com.sfc.ai.core.media.MediaConversationSupport;
import com.sfc.ai.core.media.MediaInputPolicyRegistry;
import com.sfc.ai.core.media.MediaMessageHydrator;
import com.sfc.ai.core.session.AiTurnRecordService;
import com.sfc.ai.core.session.SessionToolCallCompensator;
import com.sfc.ai.service.impl.AiConversationServiceImpl;
import com.sfc.ai.service.impl.AiAttachmentServiceImpl;
import com.sfc.ai.service.impl.AiMcpServerServiceImpl;
import com.sfc.ai.service.impl.AiUserMcpPreferenceServiceImpl;
import com.sfc.ai.service.impl.LlmModelServiceImpl;
import com.sfc.ai.service.AiAttachmentStorageRegistrar;
import com.sfc.ai.service.impl.LlmProviderServiceImpl;
import com.sfc.ai.service.impl.SensitiveToolCallRecordServiceImpl;
import com.sfc.ai.core.tool.SensitiveToolRegistry;
import com.sfc.ai.core.tool.ToolProvider;
import com.sfc.ai.tool.CommonTools;
import com.sfc.ai.tool.Base64SaveTools;
import com.sfc.ai.tool.Base64Tools;
import com.sfc.ai.tool.HttpFetchTools;
import com.sfc.ai.tool.NetDiskTools;
import com.sfc.ai.tool.NetdiskImageTools;
import com.sfc.ai.tool.TextSearchTools;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * AI 服务的装配中枢。
 *
 * <p><b>为什么保留 {@code @Import} 这种显式清单形式：</b>被导入的这些类里，大部分
 * （Service 实现、核心组件、Tool）并没有 {@code @Service}/{@code @Component} 等构造型注解，
 * 插件期是靠这里的显式 {@code @Import} 装配的。迁移为微服务后<b>刻意不改写为组件扫描</b>，
 * 以保证 Bean 集合与插件期逐字一致、不产生装配漂移。</p>
 *
 * <p>入口：{@link AiServiceApplication} 通过 {@code @Import(AiAutoConfiguration.class)} 引入本类。
 * 本类不再是 Boot 自动配置（原先靠 {@code META-INF/spring/...AutoConfiguration.imports} 注册，
 * 该文件已随「去插件化」删除）。</p>
 */
@Configuration
@EnableConfigurationProperties({AiMcpProperties.class, AiBase64Properties.class, AiLlmProperties.class,
        AiHttpProperties.class, AiAttachmentProperties.class})
@Import({
        AiAttachmentController.class,
        AiAttachmentServiceImpl.class,
        AiAttachmentStorageRegistrar.class,
        LlmProviderController.class,
        LlmModelController.class,
        LlmProviderServiceImpl.class,
        LlmModelServiceImpl.class,
        LlmModelListClient.class,
        OpenRouterModelMetadataClient.class,
        LlmModelMetadataCacheService.class,
        LlmModelDiscoveryService.class,
        LlmQueryController.class,
        AiMcpServerController.class,
        AiMcpServerServiceImpl.class,
        AiUserMcpPreferenceServiceImpl.class,
        McpSecurityValidator.class,
        McpClientManager.class,
        HttpFetchClient.class,
        ChatClientService.class,
        AiWebSocketConfig.class,
        AgentExecutorFactory.class,
        AiChatWebSocketHandler.class,
        LlmChatAdapterRegistry.class,
        OpenAiChatAdapter.class,
        DeepSeekChatAdapter.class,
        LlmAdapterController.class,
        AiConversationController.class,
        AiConversationServiceImpl.class,
        CommonTools.class,
        NetDiskTools.class,
        TextSearchTools.class,
        HttpFetchTools.class,
        Base64Tools.class,
        Base64SaveTools.class,
        NetdiskImageTools.class,
        ImageMediaInputPolicy.class,
        MediaInputPolicyRegistry.class,
        MediaCapabilitySupport.class,
        MediaMessageHydrator.class,
        MediaConversationSupport.class,
        ConversationTitleGenerator.class,
        ChatRunner.class,
        LlmResolver.class,
        SessionToolCallCompensator.class,
        AiTurnRecordService.class,
        ToolProvider.class,
        SensitiveToolRegistry.class,
        SensitiveToolCallRecordServiceImpl.class,
        SensitiveToolCallRecordController.class
})
public class AiAutoConfiguration {

}
