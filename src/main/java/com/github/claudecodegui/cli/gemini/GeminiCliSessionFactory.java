package com.github.claudecodegui.cli.gemini;

import com.github.claudecodegui.bridge.NodeService;
import com.github.claudecodegui.cli.CliSession;
import com.github.claudecodegui.cli.CliSessionFactory;
import com.github.claudecodegui.cli.common.ChannelCliSession;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.service.lifecycle.LifecycleObservabilityService;

/**
 * Gemini(Antigravity CLI,agy)会话工厂。
 * <p>
 * agy 无官方 SDK 直连,Java 侧不直 spawn agy 二进制,而是经
 * {@link ChannelCliSession} spawn ai-bridge channel-manager.js gemini send,
 * 由 ai-bridge {@code services/gemini/message-service.js} 完成 agy NDJSON→marker 转换。
 * 声明 provider 路由键 {@link CommonConstants#PROVIDER_GEMINI},由 CliSessionManager
 * 注册表查表调用。对称 {@link com.github.claudecodegui.cli.omp.OmpCliSessionFactory}。
 */
public class GeminiCliSessionFactory implements CliSessionFactory {
    // ⚠️ 构造期不可解析 NodeService(内部 new EnvironmentConfigurator 触碰 IntelliJ 平台
    // Application 单例):CliSessionManager 装配发生在 ClaudeSession 构造链上,纯 JUnit
    // 环境(无 Application)会 NPE。惰性到 create() 首次调用。
    private volatile NodeService nodeService;
    private final LifecycleObservabilityService lifecycleService;

    public GeminiCliSessionFactory() {
        this(null, null);
    }

    public GeminiCliSessionFactory(NodeService nodeService) {
        this.nodeService = nodeService;
        this.lifecycleService = null;
    }

    public GeminiCliSessionFactory(NodeService nodeService, LifecycleObservabilityService lifecycleService) {
        this.nodeService = nodeService;
        this.lifecycleService = lifecycleService;
    }

    private NodeService nodeService() {
        if (nodeService == null) {
            nodeService = NodeService.getInstance();
        }
        return nodeService;
    }

    @Override
    public String provider() {
        return CommonConstants.PROVIDER_GEMINI;
    }

    @Override
    public CliSession create(String tabId) {
        return new ChannelCliSession(tabId, ProviderType.GEMINI, nodeService(), lifecycleService);
    }
}
