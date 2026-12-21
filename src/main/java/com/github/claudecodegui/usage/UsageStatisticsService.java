package com.github.claudecodegui.usage;

import com.github.claudecodegui.bridge.NodeDetector;
import com.github.claudecodegui.cli.common.CliConstants;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.util.ClaudeConfigDir;
import com.google.gson.Gson;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static com.github.claudecodegui.usage.UsageParser.Source;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;

/**
 * Runs usage scans behind the typed GET_USAGE_STATISTICS action and serves aggregated
 * reports: the upstream webview report.worker aggregation is sunk here (业务下沉后端).
 * Scan state lives on a single-threaded pool; every publish swaps an immutable row list
 * so report/export requests never block behind a running scan.
 */
public final class UsageStatisticsService {
    /** Scan windows queue here; report/export reads run on their own single worker. */
    private static final Executor SCANS = AppExecutorUtil.createBoundedApplicationPoolExecutor("CC GUI usage scan", 1);
    private static final Executor REPORTS = AppExecutorUtil.createBoundedApplicationPoolExecutor("CC GUI usage report", 1);
    private static final Executor SAVES = AppExecutorUtil.getAppExecutorService();
    private static final Gson GSON = new Gson();
    private static final Pattern REQUEST_ID = Pattern.compile("[a-zA-Z0-9-]{1,64}");
    private static final Pattern ISO_DAY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final String CSV_HEADER = "Date,Source,Tokens,Input,Output,Cache,Reasoning,USD,Chats\r\n";

    private final HandlerContext context;
    private final AtomicReference<String> active = new AtomicReference<>();
    /** Published rows read by report/export; replaced atomically on the scan worker. */
    private volatile List<UsageReportAggregator.Row> published = List.of();
    /** Snapshot slices of the running scan; only touched on the scan worker. */
    private List<UsageReportAggregator.Row> pending = new ArrayList<>();
    private boolean publishedOnce;

    public UsageStatisticsService(HandlerContext context) { this.context = context; }

    public void dispose() { active.set(null); }

    /**
     * Starts (or restarts) a scan for the requesting webview. A stale request id makes the
     * running scan cancel itself through its sentinel; its task then leaves quietly.
     */
    public void startScan(String requestId, String sourceName) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) {
            return;
        }
        final Source only;
        if (sourceName != null && !sourceName.isEmpty()) {
            try {
                only = Source.valueOf(sourceName);
            } catch (IllegalArgumentException invalid) {
                return;
            }
        } else {
            only = null;
        }
        // Overwriting the active id also cancels a running scan through its sentinel.
        active.set(requestId);
        long requested = System.currentTimeMillis();
        SCANS.execute(() -> {
            if (!requestId.equals(active.get()) || context.isDisposed()) {
                return;
            }
            pending = new ArrayList<>();
            try {
                new UsageScan(roots(), () -> !requestId.equals(active.get()) || context.isDisposed(),
                        this::onScanUpdate).run(only, requested);
            } catch (Exception failed) {
                // Cancellations clear the active id first, so only genuine failures report back.
                if (requestId.equals(active.get())) {
                    send(requestId, "failed", null, 0);
                }
            } finally {
                active.compareAndSet(requestId, null);
            }
        });
    }

    public void cancelScan(String requestId) {
        if (requestId == null) {
            return;
        }
        active.updateAndGet(current -> requestId.equals(current) ? null : current);
    }

    /** Snapshot slices of a scan accumulate here; done/error publish them as one immutable report source. */
    private void onScanUpdate(UsageScan.Update update) {
        if (update.batch() != null) {
            pending.addAll(UsageReportAggregator.rows(List.of(update.batch())));
        }
        if (update.updated() > 0
                && ("cached".equals(update.phase()) || "error".equals(update.phase()) || "done".equals(update.phase()))
                && (!pending.isEmpty() || !publishedOnce)) {
            published = List.copyOf(pending);
            pending = new ArrayList<>();
            publishedOnce = true;
        }
        if (!"batch".equals(update.phase())) {
            send(active.get(), update.phase(), update.sources(), update.updated());
        }
    }

    /** Aggregates the published rows for the requested filter and pushes the report downstream. */
    public void report(String requestId, UsageReportAggregator.Filter filter) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches() || !valid(filter)) {
            return;
        }
        REPORTS.execute(() -> {
            if (context.isDisposed()) {
                return;
            }
            JsonObject payload = new JsonObject();
            payload.addProperty("requestId", requestId);
            payload.add("report", GSON.toJsonTree(UsageReportAggregator.aggregate(published, filter)));
            dispatch(DownstreamEvent.USAGE_REPORT, GSON.toJson(payload));
        });
    }

    /** Aggregates and saves the daily CSV behind a save-file dialog; reports ok=false on refusal/failure. */
    public void exportCsv(String requestId, UsageReportAggregator.Filter filter) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches() || !valid(filter)) {
            return;
        }
        REPORTS.execute(() -> {
            if (context.isDisposed()) {
                return;
            }
            String csv = UsageReportAggregator.csv(UsageReportAggregator.aggregate(published, filter));
            ApplicationManager.getApplication().invokeLater(() -> saveCsv(requestId, csv));
        });
    }

    private void saveCsv(String requestId, String csv) {
        if (context.isDisposed()) {
            return;
        }
        try {
            var dialog = new FileSaverDescriptor("CC GUI usage CSV", "", "csv");
            var file = FileChooserFactory.getInstance().createSaveFileDialog(dialog, context.getProject())
                    .save((VirtualFile) null, "ccgui-usage.csv");
            if (file == null) {
                result(requestId, null);
                return;
            }
            Path target = file.getFile().toPath();
            SAVES.execute(() -> {
                Boolean ok = false;
                try {
                    if (target.toString().endsWith(".csv")) {
                        Files.writeString(target, '\uFEFF' + CSV_HEADER + csv + "\r\n",
                                CREATE, TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                        ok = true;
                    }
                } catch (Exception ignored) {
                    // Keep the failure result for the webview.
                }
                result(requestId, ok);
            });
        } catch (RuntimeException dialogFailed) {
            result(requestId, false);
        }
    }

    private void result(String requestId, Boolean ok) {
        JsonObject payload = new JsonObject();
        payload.addProperty("requestId", requestId);
        payload.add("ok", ok == null ? JsonNull.INSTANCE : new JsonPrimitive(ok));
        dispatch(DownstreamEvent.USAGE_EXPORT_RESULT, GSON.toJson(payload));
    }

    private void send(String requestId, String phase, Map<Source, UsageScan.Progress> sources, long updated) {
        JsonObject payload = new JsonObject();
        payload.addProperty("requestId", requestId);
        payload.addProperty("phase", phase);
        if (updated > 0) {
            payload.addProperty("updated", updated);
        }
        if (sources != null && !sources.isEmpty()) {
            JsonObject all = new JsonObject();
            for (Map.Entry<Source, UsageScan.Progress> entry : sources.entrySet()) {
                UsageScan.Progress p = entry.getValue();
                JsonObject one = new JsonObject();
                one.addProperty("total", p.total);
                one.addProperty("done", p.done);
                one.addProperty("failed", p.failed);
                all.add(entry.getKey().name(), one);
            }
            payload.add("sources", all);
        }
        dispatch(DownstreamEvent.USAGE_SCAN_UPDATE, GSON.toJson(payload));
    }

    private void dispatch(DownstreamEvent event, String payloadJson) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!context.isDisposed()) {
                context.dispatchEvent(event.value(), payloadJson);
            }
        });
    }

    private static boolean valid(UsageReportAggregator.Filter filter) {
        return filter != null && filter.period() >= 0 && filter.period() <= 4
                && filter.source() != null && ISO_DAY.matcher(filter.today()).matches()
                && ISO_DAY.matcher(filter.from()).matches() && ISO_DAY.matcher(filter.to()).matches()
                && parseable(filter.from()) && parseable(filter.to()) && parseable(filter.today());
    }

    private static boolean parseable(String day) {
        try {
            LocalDate.parse(day);
            return true;
        } catch (java.time.format.DateTimeParseException invalid) {
            return false;
        }
    }

    private static UsageScan.Roots roots() {
        Path home = Path.of(NodeDetector.resolveHomeForFileOps());
        return new UsageScan.Roots(Path.of(PathManager.getSystemPath(), "ccgui-usage"),
                codexHome(home), ClaudeConfigDir.current(), home.resolve(".gemini"),
                configured("DSH_HOME", home.resolve(".dsh")),
                configured("XDG_DATA_HOME", home.resolve(".local/share")).resolve("opencode"));
    }

    private static Path codexHome(Path home) {
        String value = System.getenv(CliConstants.ENV_CODEX_HOME);
        return value != null && Path.of(value).isAbsolute() ? Path.of(value) : home.resolve(CommonConstants.DIR_CODEX);
    }

    private static Path configured(String name, Path fallback) {
        String value = System.getenv(name);
        return value != null && Path.of(value).isAbsolute() ? Path.of(value) : fallback;
    }
}
