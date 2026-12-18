package com.github.claudecodegui.handler.queue;

import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.session.ClaudeSession;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;

/**
 * Correlated, page-bound queue-cache requests for the typed action
 * {@code queue_recovery}. Disk work never runs on the EDT or JCEF thread;
 * replies travel through {@link DownstreamEvent#QUEUE_RECOVERY_RESPONSE} with
 * the originating {@code requestId} so the webview promise layer can match
 * them. Replaced sessions are retired lazily on the next request (the bind
 * branch also releases every other binding of the live page), so no explicit
 * session-change hook is required.
 */
public final class QueueRecoveryService {
    private final QueueRecoveryStore store;
    private final ExecutorService executor;
    private final Map<String, Binding> bindings = new HashMap<>();
    private volatile boolean disposed;

    private record Binding(String key, String sessionId, ClaudeSession session, BooleanSupplier alive) { }

    private static final class GlobalStore {
        private static final QueueRecoveryStore INSTANCE = new QueueRecoveryStore(Path.of(PathManager.getSystemPath(), "ccgui", "queue-recovery"));
    }

    public QueueRecoveryService(HandlerContext context) {
        this(context, GlobalStore.INSTANCE, AppExecutorUtil.createBoundedApplicationPoolExecutor("CC GUI queue recovery", 1));
    }

    QueueRecoveryService(HandlerContext context, QueueRecoveryStore store, ExecutorService executor) {
        this.context = context;
        this.store = store;
        this.executor = executor;
    }

    private final HandlerContext context;

    /** Entry point wired by the typed handler; the payload carries one action. */
    public void handle(String content) {
        if (disposed || context.isDisposed() || content == null) {
            return;
        }
        purgeStaleBindings();
        ClaudeSession session = context.getSession();
        String provider = context.getCurrentProvider();
        BooleanSupplier alive = () -> !disposed && !context.isDisposed() && !context.getProject().isDisposed()
                && context.getSession() == session && Objects.equals(context.getCurrentProvider(), provider);
        executor.execute(() -> process(content, session, provider, alive));
    }

    private void process(String content, ClaudeSession session, String provider, BooleanSupplier alive) {
        JsonObject response = new JsonObject();
        try {
            JsonObject request = JsonParser.parseString(content).getAsJsonObject();
            String requestId = nullable(request, "requestId");
            if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
                throw new IllegalStateException("INVALID_REQUEST");
            }
            response.addProperty("requestId", requestId);
            if (content.length() > 64 * 1024 * 1024) {
                throw new IllegalStateException("QUEUE_QUOTA_EXCEEDED");
            }
            String requestedSession = nullable(request, "sessionId");
            if (session == null || !alive.getAsBoolean() || !Objects.equals(provider, nullable(request, "provider"))
                    || !Objects.equals(session.getSessionId(), requestedSession)) {
                throw new IllegalStateException("STALE_BINDING");
            }
            String action = request.get("action").getAsString();
            String owner = nullable(request, "owner");
            String project = context.getProject().getBasePath();
            if (project == null) {
                throw new IllegalStateException("STALE_BINDING");
            }
            if ("bind".equals(action)) {
                String key;
                BooleanSupplier boundAlive = () -> alive.getAsBoolean()
                        && (requestedSession == null || Objects.equals(session.getSessionId(), requestedSession));
                if (owner == null) {
                    for (Map.Entry<String, Binding> entry : bindings.entrySet()) {
                        Binding existing = entry.getValue();
                        if (existing.session() == session && store.isAlive(entry.getKey())
                                && Objects.equals(existing.sessionId(), requestedSession)) {
                            owner = entry.getKey();
                            break;
                        }
                    }
                }
                if (owner != null && bindings.containsKey(owner) && store.isAlive(owner)) {
                    Binding previous = bindings.get(owner);
                    if (previous.session() == session && previous.alive().getAsBoolean()
                            && Objects.equals(previous.sessionId(), requestedSession)) {
                        key = previous.key();
                    } else if (previous.session() == session && previous.alive().getAsBoolean()
                            && previous.sessionId() == null && requestedSession != null) {
                        key = QueueRecoveryStore.sessionKey(project, provider, requestedSession);
                        store.migrate(owner, previous.key(), key, boundAlive);
                    } else {
                        key = QueueRecoveryStore.sessionKey(project, provider,
                                requestedSession == null ? "provisional-" + UUID.randomUUID() : requestedSession);
                        owner = store.bind(key, boundAlive);
                    }
                } else {
                    key = QueueRecoveryStore.sessionKey(project, provider,
                            requestedSession == null ? "provisional-" + UUID.randomUUID() : requestedSession);
                    owner = store.bind(key, boundAlive);
                }
                bindings.put(owner, new Binding(key, requestedSession, session, boundAlive));
                String activeOwner = owner;
                bindings.keySet().removeIf(previousOwner -> {
                    if (previousOwner.equals(activeOwner)) {
                        return false;
                    }
                    store.release(previousOwner);
                    return true;
                });
                response.addProperty("owner", owner);
                response.addProperty("revision", store.revision(key, owner));
            } else {
                Binding binding = bindings.get(owner);
                if (binding == null || binding.session() != session || !binding.alive().getAsBoolean()
                        || !Objects.equals(binding.sessionId(), requestedSession)) {
                    throw new IllegalStateException("STALE_BINDING");
                }
                switch (action) {
                    case "putAttachment" -> response.addProperty("blobHash",
                            store.putAttachment(binding.key(), owner, request.getAsJsonObject("attachment")));
                    case "write" -> store.write(binding.key(), owner, request.get("revision").getAsLong(), request.getAsJsonArray("items"));
                    case "markDispatch" -> store.markDispatch(binding.key(), owner, request.get("revision").getAsLong(),
                            request.get("itemId").getAsString());
                    case "restore", "retryItem" -> response.add("items", store.restore(binding.key(), owner,
                            request.get("revision").getAsLong(), request.getAsJsonArray("items"), sources(request),
                            "retryItem".equals(action) ? request.get("itemId").getAsString() : null,
                            request.getAsJsonArray("requestedIds")));
                    case "discard" -> store.discard(binding.key(), owner, sources(request), nullable(request, "itemId"));
                    case "list" -> {
                        response.add("items", store.currentItems(binding.key(), owner));
                        response.addProperty("revision", store.revision(binding.key(), owner));
                    }
                    default -> throw new IllegalStateException("INVALID_REQUEST");
                }
            }
            try {
                response.add("candidates", store.candidates(bindings.get(owner).key(), owner));
            } catch (java.io.IOException error) {
                // A failed refresh cannot undo an already committed restore.
                if (!response.has("items")) {
                    throw error;
                }
            }
            response.addProperty("ok", true);
        } catch (Exception error) {
            response.addProperty("ok", false);
            String message = error.getMessage();
            response.addProperty("error", message != null && message.matches("[A-Z_]{3,48}") ? message : "QUEUE_STORAGE_FAILED");
        }
        context.dispatchEvent(DownstreamEvent.QUEUE_RECOVERY_RESPONSE.value(), response.toString());
    }

    private static JsonArray sources(JsonObject request) {
        JsonArray sources = request.getAsJsonArray("sourceOwners");
        return sources == null ? new JsonArray() : sources;
    }

    public static void clearDeleted(String project, String provider, Collection<String> sessionIds) {
        if (project == null || provider == null) {
            return;
        }
        for (String sessionId : sessionIds) {
            try {
                GlobalStore.INSTANCE.clearSession(QueueRecoveryStore.sessionKey(project, provider, sessionId));
            } catch (java.io.IOException error) {
                com.intellij.openapi.diagnostic.Logger.getInstance(QueueRecoveryService.class)
                        .warn("Could not clear deleted session queue cache", error);
            }
        }
    }

    private static String nullable(JsonObject request, String name) {
        return request.has(name) && !request.get(name).isJsonNull() ? request.get(name).getAsString() : null;
    }

    /** Releases bindings captured by a session instance that is no longer current. */
    private synchronized void purgeStaleBindings() {
        if (disposed) {
            return;
        }
        ClaudeSession current = context.getSession();
        bindings.entrySet().removeIf(entry -> {
            if (entry.getValue().session() == current) {
                return false;
            }
            store.release(entry.getKey());
            return true;
        });
    }

    public synchronized void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        executor.execute(() -> {
            bindings.keySet().forEach(store::release);
            bindings.clear();
        });
        executor.shutdown();
    }
}
