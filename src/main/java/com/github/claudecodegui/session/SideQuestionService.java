package com.github.claudecodegui.session;

import com.github.claudecodegui.bridge.NodeService;
import com.github.claudecodegui.cli.common.CliConstants;
import com.github.claudecodegui.cli.common.CliEnvironmentBuilder;
import com.github.claudecodegui.cli.common.CliSettings;
import com.github.claudecodegui.mcp.McpGatewayCliConfig;
import com.github.claudecodegui.mcp.McpGatewayService;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.GsonHolder;
import com.github.claudecodegui.util.PlatformUtils;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * /btw 侧问执行器:主回合运行中,在独立的一次性 CLI 进程里回答侧问。
 *
 * <p>承载与远程不同(daemon/runtime registry 已随 SDK 模式移除):本地每次侧问
 * spawn 一个 {@code claude -p --output-format json} 短命进程,不经主会长驻通道,
 * 也不写主会话 transcript——面板里的答案与主对话完全隔离(远程同语义)。
 * 进程经 {@code registerAuxiliaryProcess} 纳入生命周期管理,项目关闭即被拒/清理;
 * 超时与取消走 {@link PlatformUtils#terminateProcess} 杀进程树。
 *
 * <p>所有失败路径(校验不过/spawn 失败/超时/无答案/解析失败)都经回调必答
 * error——静默丢弃会让前端干等到超时({@code history.directory.result} 同承诺)。
 */
public final class SideQuestionService {
    private static final Logger LOG = Logger.getInstance(SideQuestionService.class);

    /** 单次侧问的硬上限;CLI 冷启动 + 一次问答的保守余量。 */
    static final long TIMEOUT_MS = 150_000;

    /** 可注入进程执行器(单测用 fake 替代真实 CLI spawn);返回 CLI 的 stdout 全文。 */
    public interface QuestionRunner {
        String run(String question, String model, String cwd, ActiveQuestion handle) throws Exception;
    }

    /** 在途侧问句柄:进程由执行器 attach;cancel 置位并杀已 attach 的进程树。 */
    public static final class ActiveQuestion {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Process process;

        void attach(Process process) {
            this.process = process;
            if (cancelled.get()) {
                PlatformUtils.terminateProcess(process);
            }
        }

        public void cancel() {
            cancelled.set(true);
            Process current = process;
            if (current != null && current.isAlive()) {
                PlatformUtils.terminateProcess(current);
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }
    }

    private final Supplier<String> currentProvider;
    private final Supplier<String> currentModel;
    private final Supplier<String> currentCwd;
    private final McpGatewayService gatewayService;
    private final Consumer<String> resultDispatch;
    private final QuestionRunner runner;
    private final ConcurrentHashMap<String, ActiveQuestion> pending = new ConcurrentHashMap<>();

    public SideQuestionService(Supplier<String> currentProvider,
                               Supplier<String> currentModel,
                               Supplier<String> currentCwd,
                               McpGatewayService gatewayService,
                               Consumer<String> resultDispatch) {
        this(currentProvider, currentModel, currentCwd, gatewayService, resultDispatch,
                (question, model, cwd, handle) -> runCliQuestion(question, model, cwd, handle, gatewayService));
    }

    SideQuestionService(Supplier<String> currentProvider,
                        Supplier<String> currentModel,
                        Supplier<String> currentCwd,
                        McpGatewayService gatewayService,
                        Consumer<String> resultDispatch,
                        QuestionRunner runner) {
        this.currentProvider = currentProvider;
        this.currentModel = currentModel;
        this.currentCwd = currentCwd;
        this.gatewayService = gatewayService;
        this.resultDispatch = resultDispatch;
        this.runner = runner;
    }

    /** 侧问入口;永不抛出,所有结果(含失败)经 resultDispatch 必答。 */
    public void ask(String requestId, String question) {
        if (requestId == null || requestId.isBlank() || !requestId.matches("[a-zA-Z0-9_-]{1,100}")) {
            LOG.warn("[SideQuestion] invalid requestId, dropped");
            return;
        }
        if (question == null || question.isBlank()) {
            dispatchError(requestId, "side_question_empty");
            return;
        }
        if (!ProviderType.CLAUDE.value().equals(currentProvider.get())) {
            dispatchError(requestId, "side_question_unsupported");
            return;
        }
        ActiveQuestion handle = new ActiveQuestion();
        if (pending.putIfAbsent(requestId, handle) != null) {
            return; // 重复 requestId 幂等忽略(同 id 在途)
        }
        String model = blankToNull(currentModel.get());
        String cwd = blankToNull(currentCwd.get());
        CompletableFuture.runAsync(() -> {
            try {
                long start = System.nanoTime();
                String stdout = runner.run(question, model, cwd, handle);
                pending.remove(requestId);
                String answer = extractAnswer(stdout);
                LOG.info(String.format("[SideQuestion] answered in %d ms (chars=%d)",
                        (System.nanoTime() - start) / 1_000_000, answer.length()));
                dispatchOk(requestId, answer);
            } catch (Exception e) {
                pending.remove(requestId);
                dispatchError(requestId, errorCodeFor(e));
                if (!(e instanceof CancelledException) && !(e instanceof TimeoutException)) {
                    LOG.warn("[SideQuestion] failed: " + e.getMessage());
                }
            }
        });
    }

    /** 取消在途侧问:杀进程树;结果不再应答(前端 waiter 已撤,迟到回执无匹配即弃)。 */
    public void cancel(String requestId) {
        if (requestId == null) {
            return;
        }
        ActiveQuestion handle = pending.remove(requestId);
        if (handle != null) {
            handle.cancel();
        }
    }

    /** 取消信号(包级可见供测试 runner 模拟);落 side_question_cancelled 错误码。 */
    static final class CancelledException extends RuntimeException {
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String errorCodeFor(Exception e) {
        if (e instanceof CancelledException) {
            return "side_question_cancelled";
        }
        if (e instanceof TimeoutException) {
            return "side_question_timeout";
        }
        return "side_question_model_failed";
    }

    private void dispatchOk(String requestId, String answer) {
        JsonObject payload = new JsonObject();
        payload.addProperty("requestId", requestId);
        payload.addProperty("status", "ok");
        payload.addProperty("answer", answer == null ? "" : answer);
        resultDispatch.accept(payload.toString());
    }

    private void dispatchError(String requestId, String errorCode) {
        JsonObject payload = new JsonObject();
        payload.addProperty("requestId", requestId);
        payload.addProperty("status", "error");
        payload.addProperty("error", errorCode);
        resultDispatch.accept(payload.toString());
    }

    /** 从 {@code --output-format json} 的单对象输出提取 result 字段。 */
    static String extractAnswer(String stdout) {
        if (stdout == null || stdout.isBlank()) {
            throw new IllegalStateException("empty CLI output");
        }
        JsonObject parsed;
        try {
            parsed = GsonHolder.GSON.fromJson(stdout.trim(), JsonObject.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("CLI output is not JSON");
        }
        if (parsed == null || !parsed.has("result") || parsed.get("result").isJsonNull()) {
            throw new IllegalStateException("CLI output has no result field");
        }
        return parsed.get("result").getAsString();
    }

    /** 真实 CLI 执行(默认 runner):spawn {@code claude -p --output-format json [--model M]},问题经 stdin 投递。 */
    static String runCliQuestion(String question, String model, String cwd, ActiveQuestion handle,
                                 McpGatewayService gatewayService)
            throws Exception {
        List<String> command = new ArrayList<>();
        command.add(ProviderType.CLAUDE.cliCommandForPlatform());
        command.add("-p");
        command.add("--output-format");
        command.add("json");
        if (model != null) {
            command.add("--model");
            command.add(model);
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.clear();
        env.putAll(CliEnvironmentBuilder.buildBaseEnvironment());
        env.putAll(CliSettings.readClaudeCliEnvironment());
        env.put(CliConstants.ARG_NO_COLOR, "1");
        CliEnvironmentBuilder.configureClaudeConfigDir(env);
        CliEnvironmentBuilder.configureProjectPath(env, cwd);
        if (gatewayService != null) {
            McpGatewayCliConfig gatewayConfig = gatewayService.buildCliConfig(
                    ProviderType.CLAUDE, "side-question", cwd);
            if (gatewayConfig != null && gatewayConfig.usable()) {
                env.putAll(gatewayConfig.environment());
            }
        }
        if (cwd != null && new File(cwd).isDirectory()) {
            builder.directory(new File(cwd));
        } else {
            builder.directory(new File(PlatformUtils.getHomeDirectory()));
        }

        Process process = builder.start();
        try {
            NodeService nodeService = NodeService.getInstance();
            if (nodeService.getProcessManager() != null) {
                nodeService.getProcessManager().registerAuxiliaryProcess(process);
            }
        } catch (Exception ignored) {
            // 服务未就绪/项目关闭:进程未被纳入生命周期管理,仍由本服务的超时与取消兜底。
        }
        handle.attach(process);
        if (handle.isCancelled()) {
            throw new CancelledException();
        }

        StringBuilder stdout = new StringBuilder();
        Thread drain = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buffer = new char[4096];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    stdout.append(buffer, 0, read);
                }
            } catch (IOException ignored) {
                // 进程被终止时流关闭;已读部分足够诊断。
            }
        }, "side-question-drain");
        drain.setDaemon(true);
        drain.start();
        // stdin 写入并关闭(防子进程阻塞读);进程提前退出(如被取消)时写失败属预期。
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(question.getBytes(StandardCharsets.UTF_8));
            stdin.flush();
        } catch (IOException ignored) {
            // 同上
        }
        boolean finished = process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        drain.join(5_000);
        if (handle.isCancelled()) {
            throw new CancelledException();
        }
        if (!finished) {
            PlatformUtils.terminateProcess(process);
            throw new TimeoutException("side question exceeded " + TIMEOUT_MS + " ms");
        }
        return stdout.toString();
    }
}
