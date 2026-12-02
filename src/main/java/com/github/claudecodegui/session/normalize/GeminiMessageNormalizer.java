package com.github.claudecodegui.session.normalize;

import com.github.claudecodegui.provider.common.MessageCallback;

/**
 * Gemini(Antigravity agy)消息归一化器(透传实现)。
 * <p>
 * Gemini 的事件解析在更底层完成——CLI 模式由 {@code ChannelCliSession} 经 ai-bridge
 * gemini channel 把 agy NDJSON 流映射到统一 {@code MSG_*} marker 协议。因此到达本归一化器时,
 * 事件已是统一 {@code MSG_*} 协议,无需再做 provider 专属转换,直接透传给下游 handler。
 * <p>
 * 与 {@link GrokMessageNormalizer} 同构(继承
 * {@link ForwardingMessageNormalizer} 空壳);不注册则回退 Claude 归一化器(协议事件错配)。
 */
public final class GeminiMessageNormalizer extends ForwardingMessageNormalizer {
    public GeminiMessageNormalizer(MessageCallback delegate) {
        super(delegate);
    }
}
