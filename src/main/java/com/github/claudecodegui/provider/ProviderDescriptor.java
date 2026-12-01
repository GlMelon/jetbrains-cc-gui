package com.github.claudecodegui.provider;

import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.PlatformUtils;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Provider 描述符 —— F1 / S4-1C+「配置驱动 Provider 扩展」的地基。
 *
 * <p>描述一个 Provider 的可配置元信息:协议 id、显示名、CLI 命令、声明能力。
 * 与编译时固定的 {@link ProviderType} 枚举正交:{@code ProviderType} 是协议线上 provider 值的
 * SSOT(三内置 Provider),而本描述符支持<b>运行时</b>通过配置扩展 Provider 集合(自定义 Provider),
 * 无需第三方 JVM 代码 / 沙箱(JDK17 SecurityManager 已废弃,见 S4-1C+ 决策)。
 *
 * <p>内置三 Provider 默认值复用 {@link ProviderType}(cliCommand / displayLabel SSOT) +
 * {@link ProviderCapability}(全能力声明),保证与既有装配行为等价;自定义 Provider 从配置 JSON 加载,
 * 经 {@link ProviderDescriptorRegistry} 聚合后供通用 SessionRuntime(由 CLI 命令模板驱动)消费,
 * 实现「添加 Provider 无需改约 32 个静态接触点」的目标(替代 AGENTS.md E7 手工装配)。
 *
 * <p>SDK 调用模式已移除,runtime 维度已消除——所有 Provider 统一 CLI 子进程,
 * 描述符不再声明 supportedRuntimes。
 */
public record ProviderDescriptor(
        String providerId,
        String displayLabel,
        String cliCommand,
        String cliCommandWindows,
        Set<ProviderCapability> capabilities
) {
    public ProviderDescriptor {
        Objects.requireNonNull(providerId, "providerId");
        providerId = providerId.trim().toLowerCase(Locale.ROOT);
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(displayLabel, "displayLabel");
        Objects.requireNonNull(cliCommand, "cliCommand");
        Objects.requireNonNull(cliCommandWindows, "cliCommandWindows");
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    /** 平台相关 CLI 命令(Windows 用 cliCommandWindows,其他用 cliCommand),对齐 {@link ProviderType#cliCommandForPlatform()}。 */
    public String cliCommandForPlatform() {
        return PlatformUtils.isWindows() ? cliCommandWindows : cliCommand;
    }

    public boolean supports(ProviderCapability capability) {
        return capabilities.contains(capability);
    }

    /** 内置 Claude Provider 描述符(复用 ProviderType SSOT,声明全能力)。 */
    public static ProviderDescriptor claude() {
        return builtin(ProviderType.CLAUDE);
    }

    public static ProviderDescriptor codex() {
        return builtin(ProviderType.CODEX);
    }

    public static ProviderDescriptor opencode() {
        return builtin(ProviderType.OPENCODE);
    }

    /** Grok Provider 描述符(streaming-json 流式 + 思考区(thought 事件)+ 历史读取)。 */
    public static ProviderDescriptor grok() {
        return cliBuiltin(ProviderType.GROK,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY);
    }

    /**
     * Kimi Provider 描述符(stream-json 流式 + 思考区(ACP 通道)+ 历史读取 + MCP)。
     * <p>
     * 思考区经 {@code kimi acp} 通道(ACP server over stdio)透出 {@code agent_thought_chunk}
     * 一等公民(2026-08-27 实测 0.38.0 确认);legacy stream-json 通道仍不透出 thinking
     * (见 {@code KimiCliStreamParser} 注释)。能力声明按通道最优承诺(ACP 通道可用时)。
     * MCP:gateway 经 ACP {@code session/new} 注入 melon_gateway http 条目
     * (2026-09-03 实测 kimi 0.38.0 生效),与 adapter 层(SessionProviderRouter 装配)同集。
     */
    public static ProviderDescriptor kimi() {
        return cliBuiltin(ProviderType.KIMI,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY,
                ProviderCapability.MCP);
    }

    /** Pi Provider 描述符(JSON 事件流 + 思考区(thinking_delta 一等公民)+ 历史(session JSONL 公开规范))。 */
    public static ProviderDescriptor pi() {
        return cliBuiltin(ProviderType.PI,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY);
    }

    /** OMP Provider 描述符(pi fork channel 模式;思考/历史经 channel + 本地 JSONL 落盘)。 */
    public static ProviderDescriptor omp() {
        return cliBuiltin(ProviderType.OMP,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY);
    }

    /** DSH Provider 描述符(host RPC 通道;思考经 reasoning-delta,历史经 host 归档面)。 */
    public static ProviderDescriptor dsh() {
        return cliBuiltin(ProviderType.DSH,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY);
    }

    /** MiniMax Provider 描述符(mcode exec stream-json;思考/历史经 delta 事件与 v2 落盘)。 */
    public static ProviderDescriptor minimax() {
        return cliBuiltin(ProviderType.MINIMAX,
                ProviderCapability.REASONING_THINKING, ProviderCapability.HISTORY);
    }

    /** Gemini(Antigravity agy)Provider 描述符(marker 协议 channel;历史经本地 SQLite 只读解析)。 */
    public static ProviderDescriptor gemini() {
        return cliBuiltin(ProviderType.GEMINI, ProviderCapability.HISTORY);
    }

    private static ProviderDescriptor builtin(ProviderType type) {
        return new ProviderDescriptor(
                type.value(),
                type.displayLabel(),
                type.cliCommand(),
                type.cliCommandWindows(),
                EnumSet.allOf(ProviderCapability.class)
        );
    }

    /**
     * 纯 CLI 内置 Provider 描述符基座:CLI_SESSION + STREAMING,按 provider 追加已落地的能力。
     * 未在此声明的能力(skills/mcp 等)保持不承诺——capability 是后端 SSOT,前端只消费不下发判断。
     */
    private static ProviderDescriptor cliBuiltin(ProviderType type, ProviderCapability... extras) {
        EnumSet<ProviderCapability> capabilities =
                EnumSet.of(ProviderCapability.CLI_SESSION, ProviderCapability.STREAMING);
        for (ProviderCapability extra : extras == null ? new ProviderCapability[0] : extras) {
            capabilities.add(extra);
        }
        return new ProviderDescriptor(
                type.value(),
                type.displayLabel(),
                type.cliCommand(),
                type.cliCommandWindows(),
                capabilities
        );
    }

    /** 内置 Provider 描述符(全 10 家),按 {@link ProviderType} 声明顺序。 */
    public static List<ProviderDescriptor> builtins() {
        return List.of(claude(), codex(), opencode(), grok(), kimi(), pi(), omp(), dsh(), minimax(), gemini());
    }
}
