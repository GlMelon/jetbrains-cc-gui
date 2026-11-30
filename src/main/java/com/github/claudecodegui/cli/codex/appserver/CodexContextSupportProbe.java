package com.github.claudecodegui.cli.codex.appserver;

import com.github.claudecodegui.cli.codex.CodexCliCommandUtils;
import com.github.claudecodegui.cli.common.CliConstants;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * codex CLI {@code additionalContext} 能力探测(移植上游 {@code sniffForContextSupport}):
 * 运行 {@code codex app-server generate-json-schema --out <tmp> --experimental},
 * 读取 {@code v2/TurnStartParams.json},检查 {@code properties.additionalContext} 是否存在。
 * 探测不启动 thread、不触碰任何会话状态;命令缺失 / 超时 / 解析失败一律 {@code false}
 * (回退消息文本信封 = 既有行为,零风险降级)。
 * <p>
 * schema 判定为纯函数({@link #schemaSupportsAdditionalContext}),进程执行为薄壳;
 * 由 {@code CodexAppServerManager} 在每次 spawn 后异步调用一次(每进程一次,上游
 * {@code contextSupportPromise ??=} 同语义)。
 */
final class CodexContextSupportProbe {

    private CodexContextSupportProbe() {
    }

    /** schema JSON → 是否声明 additionalContext(缺 properties / 非 schema / 解析失败 → false)。 */
    static boolean schemaSupportsAdditionalContext(@Nullable JsonObject schema) {
        if (schema == null
                || !schema.has(CliConstants.CODEX_SCHEMA_PROPERTIES_KEY)
                || !schema.get(CliConstants.CODEX_SCHEMA_PROPERTIES_KEY).isJsonObject()) {
            return false;
        }
        JsonObject properties = schema.getAsJsonObject(CliConstants.CODEX_SCHEMA_PROPERTIES_KEY);
        return properties.has(CliConstants.CODEX_SCHEMA_ADDITIONAL_CONTEXT_KEY);
    }

    /**
     * 运行 schema 生成并判定。executable 经 {@link CodexCliCommandUtils} 包装
     * (Windows cmd 包装同 spawn 路径)。任何异常 → false(互操作信封兜底)。
     */
    static boolean probe(@NotNull String executable) {
        Path directory = null;
        try {
            directory = Files.createTempDirectory("codex-schema-probe-");
            List<String> cmd = new ArrayList<>();
            CodexCliCommandUtils.addCodexExecutable(cmd, executable);
            cmd.add(CliConstants.CODEX_ARG_APP_SERVER);
            cmd.add(CliConstants.CODEX_ARG_APP_SERVER_SCHEMA);
            cmd.add(CliConstants.CODEX_ARG_SCHEMA_OUT);
            cmd.add(directory.toString());
            cmd.add(CliConstants.CODEX_ARG_SCHEMA_EXPERIMENTAL);

            Process process = new ProcessBuilder(cmd)
                    .redirectErrorStream(true)
                    .start();
            // stdout 必须消费(防止管道满阻塞子进程);内容无语义,丢弃
            process.getInputStream().readAllBytes();
            if (!process.waitFor(CliConstants.CODEX_SCHEMA_PROBE_TIMEOUT_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return false;
            }
            Path schema = directory.resolve(CliConstants.CODEX_SCHEMA_TURN_PARAMS_RELATIVE);
            if (!Files.exists(schema)) {
                return false;
            }
            return schemaSupportsAdditionalContext(
                    JsonParser.parseString(Files.readString(schema, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (Exception | LinkageError e) {
            return false;
        } finally {
            if (directory != null) {
                deleteRecursivelyQuietly(directory);
            }
        }
    }

    private static void deleteRecursivelyQuietly(@NotNull Path directory) {
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 清理失败不影响判定结果
                }
            });
        } catch (Exception ignored) {
            // 目录可能已被 CLI 自行清理
        }
    }
}
