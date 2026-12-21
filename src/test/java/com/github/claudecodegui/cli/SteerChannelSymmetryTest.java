package com.github.claudecodegui.cli;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * steer(B1 mid-turn 注入)三方对称性兜底(总则六·源码字符串检查范式,对称
 * {@code CliMcpGatewaySymmetryTest}):Platform 耦合无法纯单测的处理项逐格断言。
 */
public class SteerChannelSymmetryTest {

    @Test
    public void allThreeChannelsImplementSteerQueued() throws Exception {
        assertSteerImplemented("src/main/java/com/github/claudecodegui/cli/claude/ClaudeCliSession.java",
                "activePersistentProcess");
        assertSteerImplemented("src/main/java/com/github/claudecodegui/cli/codex/appserver/CodexAppServerSession.java",
                "expectedTurnId");
        assertSteerImplemented("src/main/java/com/github/claudecodegui/cli/opencode/serve/OpenCodeServeSession.java",
                "activeTurnSessionId");
    }

    /**
     * 对称性矩阵:① steerQueued 覆盖 ② 无通道时返回 null(降级队列派发)③
     * 递交结果未知 → delivered(防回队列双发)。
     */
    private static void assertSteerImplemented(String file, String channelAnchor) throws Exception {
        String source = Files.readString(Path.of(file));
        assertTrue(file + " must override steerQueued", source.contains("steerQueued"));
        assertTrue(file + " must gate on its active-turn anchor", source.contains(channelAnchor));
        assertTrue(file + " must degrade to queue dispatch when no turn is active",
                source.contains("return null"));
        assertTrue(file + " must settle delivered on unknown outcome to avoid double-send",
                source.contains("to avoid double-send"));
    }

    @Test
    public void claudeSettlementUsesCancelAsyncMessageProtocol() throws Exception {
        String process = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/cli/common/CliPersistentProcess.java"));
        // control_request 往返基建 + steer 折叠帧 uuid 锚定(严禁按文本匹配)
        assertTrue(process.contains("control_response"));
        assertTrue(process.contains("sendControlRequest"));
        assertTrue(process.contains("injectMidTurn"));
        assertTrue(process.contains("drainActiveSteerUuids"));

        String session = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/cli/claude/ClaudeCliSession.java"));
        assertTrue(session.contains("CliConstants.CLI_CONTROL_SUBTYPE_CANCEL_ASYNC_MESSAGE"));
        assertTrue(session.contains("parseCancelled"));
        // 结算必须在轮收尾处触发(正常轮 + 异常轮两条路径)
        int settleCall = countOccurrences(session, "settleSteersAfterTurn(process)");
        assertTrue("settleSteersAfterTurn must run on both turn paths, found " + settleCall,
                settleCall >= 2);
    }

    @Test
    public void steerProtocolIsRegisteredEndToEnd() throws Exception {
        String action = Files.readString(Path.of("src/main/java/com/github/claudecodegui/protocol/UpstreamAction.java"));
        assertTrue(action.contains("STEER_QUEUED_MESSAGE(\"steer_queued_message\")"));
        String event = Files.readString(Path.of("src/main/java/com/github/claudecodegui/protocol/DownstreamEvent.java"));
        assertTrue(event.contains("STEER_RESULT(\"steer.result\")"));

        String handler = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/handler/session/SteerQueuedMessageActionHandler.java"));
        assertTrue(handler.contains("UpstreamAction.STEER_QUEUED_MESSAGE"));

        String delegate = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/ui/ChatWindowDelegate.java"));
        assertTrue(delegate.contains("new SteerQueuedMessageActionHandler(sessionActionHandlers)"));

        String orchestrator = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/handler/session/SessionActionHandlers.java"));
        assertTrue(orchestrator.contains("DownstreamEvent.STEER_RESULT"));
    }

    @Test
    public void oneShotAndUnsupportedChannelsDegrade() throws Exception {
        // 接口 default = 不支持 steer 的通道(grok/kimi/pi/omp/dsh/gemini/minimax 与
        // one-shot 兜底路径)显式降级为 null,由编排层回执 rejected
        String iface = Files.readString(Path.of("src/main/java/com/github/claudecodegui/cli/CliSession.java"));
        assertTrue(iface.contains("default CompletableFuture<SteerOutcome> steerQueued(String message)"));
        assertTrue(iface.contains("return null;"));
    }

    @Test
    public void capabilityPayloadCarriesSteerAvailability() throws Exception {
        String service = Files.readString(Path.of(
                "src/main/java/com/github/claudecodegui/session/SessionCapabilityService.java"));
        assertTrue(service.contains("SessionCapabilitiesPayloadField.STEER_AVAILABLE"));
        // 空会话分支也必须带 steerAvailable=false(前端严格判型,缺键整包判失败)
        int occurrences = countOccurrences(service, "STEER_AVAILABLE");
        assertTrue("steerAvailable must be written in both build branches, found " + occurrences,
                occurrences >= 2);
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
