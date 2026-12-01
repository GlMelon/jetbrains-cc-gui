package com.github.claudecodegui.session;

import com.github.claudecodegui.handler.core.HandlerContext;
import com.intellij.openapi.project.Project;
import com.intellij.ui.jcef.JBCefBrowser;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SessionLifecycleManagerTest {

    @Test
    public void prepareForSessionResetClearsTabStatusBeforeReplacingSession() {
        FakeSessionHost host = new FakeSessionHost();
        host.streamCoalescer.onStreamStart();

        SessionLifecycleManager.prepareForSessionReset(host);

        assertTrue(host.invalidateSessionCallbacksCalled);
        assertTrue(host.clearPendingPermissionRequestsCalled);
        assertTrue(host.resetTabStatusCalled);
        assertFalse(host.streamCoalescer.isStreamActive());
        assertEquals(List.of("clearMessages"), host.javaScriptCalls);
    }

    // 修复①:标签页内新建会话应保留本标签页旧会话的 provider/model/permission 等运行时状态,
    // 而非回退全局粘性默认(粘性默认仅供"新标签页"读取上次选择)。
    @Test
    public void applyInheritedRuntimeStatePreservesOldSessionRuntime() {
        ClaudeSession oldSession = new ClaudeSession(null);
        oldSession.setProvider("codex");
        oldSession.setModel("gpt-5.5");
        oldSession.setPermissionMode("acceptEdits");

        ClaudeSession newSession = new ClaudeSession(null);

        SessionLifecycleManager.applyInheritedRuntimeState(newSession, oldSession);

        assertEquals("codex", newSession.getProvider());
        assertEquals("gpt-5.5", newSession.getModel());
        assertEquals("acceptEdits", newSession.getPermissionMode());
    }

    @Test
    public void applyInheritedRuntimeStateHandlesNullTarget() {
        // null target → 防御性 no-op(不 NPE)
        ClaudeSession source = new ClaudeSession(null);
        source.setProvider("codex");
        SessionLifecycleManager.applyInheritedRuntimeState(null, source);
    }

    @Test
    public void applyInheritedRuntimeStateHandlesNullSource() {
        // 无旧会话(首次/新标签页)→ 安全 no-op,保持新会话默认
        ClaudeSession newSession = new ClaudeSession(null);
        newSession.setProvider("claude");

        SessionLifecycleManager.applyInheritedRuntimeState(newSession, null);

        assertEquals("claude", newSession.getProvider());
    }

    @Test
    public void loadHistorySessionKeepsLiveSessionOnSameSessionReopen() {
        FakeSessionHost host = new FakeSessionHost();
        ClaudeSession live = new ClaudeSession(null);
        live.getState().setSessionId("s1");
        live.getState().setBusy(true);
        host.sessionToReturn = live;

        new SessionLifecycleManager(host).loadHistorySession("s1", null, "codex");

        // 活会话不被替换(setSession 从未被调用)、webview 流状态与消息不被清,仅释放前端过渡守卫。
        assertNull(host.lastSetSession);
        assertFalse(host.javaScriptCalls.contains("clearMessages"));
        assertTrue(host.javaScriptCalls.contains("historyLoadComplete"));
    }

    @Test
    public void isLiveSameSessionReopenMatrix() {
        ClaudeSession busy = new ClaudeSession(null);
        busy.getState().setSessionId("s1");
        busy.getState().setBusy(true);
        ClaudeSession idle = new ClaudeSession(null);
        idle.getState().setSessionId("s1");

        assertTrue(SessionLifecycleManager.isLiveSameSessionReopen("s1", busy));
        // 空闲时的同会话重开保留全量重载(磁盘刷新能力)
        assertFalse(SessionLifecycleManager.isLiveSameSessionReopen("s1", idle));
        assertFalse(SessionLifecycleManager.isLiveSameSessionReopen("s2", busy));
        assertFalse(SessionLifecycleManager.isLiveSameSessionReopen("s1", null));
        assertFalse(SessionLifecycleManager.isLiveSameSessionReopen(null, busy));
        assertFalse(SessionLifecycleManager.isLiveSameSessionReopen("  ", busy));
    }

    private static final class FakeSessionHost implements SessionLifecycleManager.SessionHost {
        private final List<String> javaScriptCalls = new ArrayList<>();
        private final StreamMessageCoalescer streamCoalescer = new StreamMessageCoalescer(new StreamMessageCoalescer.JsCallbackTarget() {
            @Override
            public void callJavaScript(String functionName, String... args) {
            }

            @Override
            public JBCefBrowser getBrowser() {
                return null;
            }

            @Override
            public boolean isDisposed() {
                return false;
            }

            @Override
            public HandlerContext getHandlerContext() {
                return null;
            }
        });
        private boolean invalidateSessionCallbacksCalled;
        private boolean clearPendingPermissionRequestsCalled;
        private boolean resetTabStatusCalled;
        ClaudeSession sessionToReturn;
        ClaudeSession lastSetSession;

        @Override
        public Project getProject() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ClaudeSession getSession() {
            return sessionToReturn;
        }

        @Override
        public void setSession(ClaudeSession session) {
            lastSetSession = session;
        }

        @Override
        public HandlerContext getHandlerContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public StreamMessageCoalescer getStreamCoalescer() {
            return streamCoalescer;
        }

        @Override
        public void clearPendingPermissionRequests() {
            clearPendingPermissionRequestsCalled = true;
        }

        @Override
        public void clearPermissionDecisionMemory() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void callJavaScript(String functionName, String... args) {
            javaScriptCalls.add(functionName);
        }

        @Override
        public boolean isDisposed() {
            return false;
        }

        @Override
        public JBCefBrowser getBrowser() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setupSessionCallbacks() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void invalidateSessionCallbacks() {
            invalidateSessionCallbacksCalled = true;
        }

        @Override
        public void setSlashCommandsFetched(boolean fetched) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setFetchedSlashCommandsCount(int count) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void resetTabStatus() {
            resetTabStatusCalled = true;
        }
    }
}
