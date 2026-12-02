package com.github.claudecodegui.service;

import com.github.claudecodegui.session.runtime.ProviderType;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link NodeProcessRegistry} package-private helpers.
 *
 * <p>The full service requires a running {@link com.intellij.openapi.project.Project},
 * so we cover the orphan-classification heuristics directly — they are the
 * security-sensitive part of the orphan scanner and must never produce false
 * positives that would let users kill unrelated Node processes.
 */
public class NodeProcessRegistryHelpersTest {

    // -- looksLikeOurProcess ----------------------------------------------------

    @Test
    public void looksLikeOurProcessMatchesDaemonJs() {
        assertTrue(NodeProcessRegistry.looksLikeOurProcess("node /Users/me/.codemoss/ai-bridge/daemon.js"));
    }

    @Test
    public void looksLikeOurProcessMatchesChannelManager() {
        assertTrue(NodeProcessRegistry.looksLikeOurProcess(
                "/usr/local/bin/node /Users/me/.codemoss/ai-bridge/channel-manager.js codex send"));
    }

    @Test
    public void looksLikeOurProcessIsCaseInsensitive() {
        assertTrue(NodeProcessRegistry.looksLikeOurProcess("NODE DAEMON.JS"));
    }

    @Test
    public void looksLikeOurProcessRejectsUnrelatedNode() {
        // Defense against false positives — must not kill arbitrary user Node processes
        assertFalse(NodeProcessRegistry.looksLikeOurProcess("node /Users/me/projects/myapp/server.js"));
    }

    @Test
    public void looksLikeOurProcessRejectsPlainNodeRepl() {
        assertFalse(NodeProcessRegistry.looksLikeOurProcess("node"));
    }

    @Test
    public void looksLikeOurProcessRejectsEmptyAndNull() {
        assertFalse(NodeProcessRegistry.looksLikeOurProcess(null));
        assertFalse(NodeProcessRegistry.looksLikeOurProcess(""));
        assertFalse(NodeProcessRegistry.looksLikeOurProcess("   "));
    }

    // -- detectProviderFromCmd --------------------------------------------------

    @Test
    public void detectProviderClassifiesDaemonAsClaude() {
        assertEquals("claude", NodeProcessRegistry.detectProviderFromCmd("node /path/daemon.js"));
    }

    @Test
    public void detectProviderClassifiesCodexCommand() {
        assertEquals("codex",
                NodeProcessRegistry.detectProviderFromCmd("node /path/channel-manager.js codex send"));
    }

    @Test
    public void detectProviderClassifiesClaudeCommand() {
        // claude appears in the path but daemon.js doesn't — still claude
        assertEquals("claude",
                NodeProcessRegistry.detectProviderFromCmd("node /path/claude-channel.js send"));
    }

    @Test
    public void detectProviderReturnsNullForUnknownCmd() {
        assertNull(NodeProcessRegistry.detectProviderFromCmd("node /path/random.js"));
    }

    @Test
    public void detectProviderHandlesNull() {
        assertNull(NodeProcessRegistry.detectProviderFromCmd(null));
    }

    // All supported providers must remain distinguishable in process command
    // lines. Mislabeling a live channel-manager process is exactly the
    // "Kill all orphans tears down a live turn" hazard.

    @Test
    public void detectProviderClassifiesGrokChannelManager() {
        // channel-manager fingerprint is the clearer signal than shared daemon.js
        assertEquals("grok",
                NodeProcessRegistry.detectProviderFromCmd("node /path/channel-manager.js grok send"));
    }

    @Test
    public void detectProviderClassifiesBareGrokCommand() {
        // grok appears without channel-manager (e.g. grok-agent stdio) — still grok
        assertEquals("grok",
                NodeProcessRegistry.detectProviderFromCmd("node /path/grok-agent.js --stdio"));
    }

    @Test
    public void detectProviderClassifiesKimiChannelManager() {
        assertEquals("kimi",
                NodeProcessRegistry.detectProviderFromCmd("node /path/channel-manager.js kimi send"));
    }

    @Test
    public void detectProviderClassifiesBareKimiCommand() {
        assertEquals("kimi",
                NodeProcessRegistry.detectProviderFromCmd("node /path/kimi-agent.js --stdio"));
    }

    @Test
    public void detectProviderCoversAllSupportedProviders() {
        // 穷举 ProviderType 枚举而非手抄名单:新增 provider 漏登记时在此失败,
        // 而不是等到孤儿扫描把它的 channel 进程标成 provider=null。
        for (ProviderType type : ProviderType.values()) {
            assertEquals(type.value(), NodeProcessRegistry.detectProviderFromCmd(
                    "node /path/channel-manager.js " + type.value() + " send"));
        }
    }

    @Test
    public void detectProviderClassifiesGeminiAfterOtherExplicitProviders() {
        // gemini 排在其余显式 provider 之后、claude 兜底之前:命令行同时含别的 provider token 时,
        // 不得被模型 slug 里的 "gemini-" 抢走。
        assertEquals("omp", NodeProcessRegistry.detectProviderFromCmd(
                "node /path/channel-manager.js omp send --model gemini-3.7-flash-high"));
        assertEquals("gemini", NodeProcessRegistry.detectProviderFromCmd(
                "node /path/channel-manager.js gemini send --model gemini-3.7-flash-high"));
    }

    @Test
    public void detectKindClassifiesGatewayAndLegacyDaemon() {
        assertEquals(NodeProcessInfo.Kind.MCP_GATEWAY,
                NodeProcessRegistry.detectKindFromCmd("node /path/mcp-gateway-server.js"));
        // stdio 代理已随 Streamable HTTP 直连退役,旧版本残留进程只按普通 orphan 处理。
        assertEquals(NodeProcessInfo.Kind.ORPHAN,
                NodeProcessRegistry.detectKindFromCmd("node /path/gateway-stdio-client.js"));
        assertEquals(NodeProcessInfo.Kind.DAEMON,
                NodeProcessRegistry.detectKindFromCmd("node /path/daemon.js"));
        assertEquals(NodeProcessInfo.Kind.ORPHAN,
                NodeProcessRegistry.detectKindFromCmd("node /path/other.js"));
        assertEquals(NodeProcessInfo.Kind.ORPHAN, NodeProcessRegistry.detectKindFromCmd(null));
    }

    @Test
    public void detectProviderChannelManagerGrokBeatsDaemonJsAmbiguity() {
        // A grok channel-manager invocation may also contain daemon.js in its
        // argv; the channel-manager+grok check must win over the daemon.js→claude
        // fallback, otherwise the live Grok daemon is mislabeled "claude".
        assertEquals("grok",
                NodeProcessRegistry.detectProviderFromCmd("node /path/daemon.js channel-manager grok"));
    }

    @Test
    public void detectProviderIgnoresCoincidentalGrokSubstring() {
        // "grokky" contains "grok" but is not the provider — word-boundary
        // matching must not mislabel a process that merely lives under such a path.
        // The command line still carries a real `kimi` token, so that is the label.
        assertEquals("kimi",
                NodeProcessRegistry.detectProviderFromCmd("node /home/grokky/tools/channel-manager.js kimi send"));
        assertNull(
                NodeProcessRegistry.detectProviderFromCmd("node /home/grokky/some-agent.js --stdio"));
    }

    @Test
    public void detectProviderIgnoresCoincidentalGeminiSubstring() {
        // "mygemini" has no word boundary around "gemini" — must not match.
        assertEquals("kimi",
                NodeProcessRegistry.detectProviderFromCmd("node /home/mygemini/channel-manager.js kimi send"));
        assertNull(
                NodeProcessRegistry.detectProviderFromCmd("node /home/mygemini/some-agent.js --stdio"));
    }

    @Test
    public void detectProviderMatchesGrokHomeStylePaths() {
        // Hyphen/dot separators are word boundaries, so real grok paths still match.
        assertEquals("grok",
                NodeProcessRegistry.detectProviderFromCmd("node /home/u/.antig-grok/grok-agent.js --stdio"));
    }

    // ============================================================================
    // Ownership check — prevents IDEA from claiming PyCharm's daemons as orphans
    // (and vice-versa) when both run AI Code GUI side-by-side.
    // ============================================================================

    @Test
    public void isOwnedByJvmMatchesOwnChildren() {
        // The happy path: a process whose parent IS this JVM is a candidate orphan.
        assertTrue(NodeProcessRegistry.isOwnedByJvm(12345L, 12345L));
    }

    @Test
    public void isOwnedByJvmRejectsForeignJvmChildren() {
        // The bug fix: IDEA must NOT claim a daemon whose parent is PyCharm's JVM,
        // otherwise "Kill all orphans" would terminate live work in PyCharm.
        assertFalse(NodeProcessRegistry.isOwnedByJvm(99999L, 12345L));
        assertFalse(NodeProcessRegistry.isOwnedByJvm(54321L, 12345L));
    }

    @Test
    public void isOwnedByJvmRejectsMissingParent() {
        // ProcessHandle.parent() returns Optional.empty() (mapped to -1L by the caller)
        // when the parent has died and the process was re-parented to init/launchd.
        // Such truly-detached orphans cannot be safely attributed to any specific
        // JVM, so we leave them alone.
        assertFalse(NodeProcessRegistry.isOwnedByJvm(-1L, 12345L));
        assertFalse(NodeProcessRegistry.isOwnedByJvm(0L, 12345L));
    }

    @Test
    public void isOwnedByJvmHandlesPidOne() {
        // PID 1 (init/launchd) means parent died and the OS re-parented. Not ours.
        assertFalse(NodeProcessRegistry.isOwnedByJvm(1L, 12345L));
    }

    // ============================================================================
    // Kill ownership guard — killByPid must refuse PIDs that are not in our own
    // snapshot, so a malformed/hostile frontend payload cannot terminate an
    // arbitrary process tree on the host.
    // ============================================================================

    @Test
    public void isPidOwnedAcceptsTrackedPid() {
        Set<Long> owned = new HashSet<>();
        owned.add(12345L);
        owned.add(67890L);
        assertTrue(NodeProcessRegistry.isPidOwned(12345L, owned));
        assertTrue(NodeProcessRegistry.isPidOwned(67890L, owned));
    }

    @Test
    public void isPidOwnedRejectsUntrackedPid() {
        // The security fix: a PID the frontend invented (or another process tree)
        // must never be eligible for termination.
        Set<Long> owned = new HashSet<>();
        owned.add(12345L);
        assertFalse(NodeProcessRegistry.isPidOwned(99999L, owned));
    }

    @Test
    public void isPidOwnedRejectsEmptyAndNullSet() {
        assertFalse(NodeProcessRegistry.isPidOwned(12345L, Collections.emptySet()));
        assertFalse(NodeProcessRegistry.isPidOwned(12345L, null));
    }

    @Test
    public void isPidOwnedRejectsNonPositivePid() {
        Set<Long> owned = new HashSet<>();
        owned.add(0L);
        owned.add(-1L);
        // Even if a bogus non-positive value somehow lands in the set, it is never killable.
        assertFalse(NodeProcessRegistry.isPidOwned(0L, owned));
        assertFalse(NodeProcessRegistry.isPidOwned(-1L, owned));
    }

    // ============================================================================
    // CLI_SESSION kill protection — persistent session
    // processes are lifecycle-managed by CliPersistentProcessRegistry (idle sweep,
    // tab/project close); a manual kill would only leave a dirty slot behind.
    // ============================================================================

    @Test
    public void isProtectedKindProtectsCliSessionOnly() {
        assertTrue(NodeProcessRegistry.isProtectedKind(NodeProcessInfo.Kind.CLI_SESSION));
        assertFalse(NodeProcessRegistry.isProtectedKind(NodeProcessInfo.Kind.DAEMON));
        assertFalse(NodeProcessRegistry.isProtectedKind(NodeProcessInfo.Kind.CHANNEL));
        assertFalse(NodeProcessRegistry.isProtectedKind(NodeProcessInfo.Kind.MCP_GATEWAY));
        assertFalse(NodeProcessRegistry.isProtectedKind(NodeProcessInfo.Kind.ORPHAN));
    }

    @Test
    public void isProtectedKindHandlesNullKind() {
        // kindOfPid returns null for unknown PIDs — must degrade to "not protected"
        // rather than throw, so the kill path keeps its ownership guard semantics.
        assertFalse(NodeProcessRegistry.isProtectedKind(null));
    }

    @Test
    public void kindOfPidResolvesKindFromSnapshot() {
        List<NodeProcessInfo> snapshot = Arrays.asList(
                NodeProcessInfo.builder().kind(NodeProcessInfo.Kind.CHANNEL).pid(100L).build(),
                NodeProcessInfo.builder().kind(NodeProcessInfo.Kind.CLI_SESSION).pid(200L).build());
        assertEquals(NodeProcessInfo.Kind.CHANNEL, NodeProcessRegistry.kindOfPid(100L, snapshot));
        assertEquals(NodeProcessInfo.Kind.CLI_SESSION, NodeProcessRegistry.kindOfPid(200L, snapshot));
    }

    @Test
    public void kindOfPidReturnsNullForUnknownPidAndDegenerateSnapshots() {
        List<NodeProcessInfo> snapshot = Collections.singletonList(
                NodeProcessInfo.builder().kind(NodeProcessInfo.Kind.CLI_SESSION).pid(200L).build());
        assertNull(NodeProcessRegistry.kindOfPid(99999L, snapshot));
        assertNull(NodeProcessRegistry.kindOfPid(200L, Collections.emptyList()));
        assertNull(NodeProcessRegistry.kindOfPid(200L, null));
    }

    @Test
    public void killProtectedConstantMatchesFrontendContract() {
        // Wire contract with NodeProcessSelect.tsx (KILL_PROTECTED_CLI_SESSION) —
        // the frontend renders a dedicated rejection toast off this exact string.
        assertEquals("cli_session_protected", NodeProcessRegistry.KILL_PROTECTED_CLI_SESSION);
    }
}
