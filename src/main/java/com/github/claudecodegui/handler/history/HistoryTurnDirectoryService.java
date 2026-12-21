package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.provider.SessionHistoryLoadResult;
import com.github.claudecodegui.provider.claude.ClaudeHistoryService;
import com.github.claudecodegui.provider.codex.CodexHistoryPageReader;
import com.github.claudecodegui.provider.codex.CodexHistoryReader;
import com.github.claudecodegui.provider.common.NativeCliHistoryReaders;
import com.github.claudecodegui.provider.common.SessionHistoryPageSlicer;
import com.github.claudecodegui.protocol.CodexHistoryPageMode;
import com.github.claudecodegui.protocol.payload.CodexHistoryPageInfoPayloadField;
import com.github.claudecodegui.session.ClaudeSession;
import com.github.claudecodegui.session.MessageParser;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.MessageJsonConverter;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 提问目录服务(B2 跨分页提问导航):只读 seek,既不动活会话也不动既有分页游标。
 *
 * <p>数据入口与 {@code LoadCodexHistoryPageActionHandler} 同源(Claude=Node bridge
 * 全量重读、Codex/Native CLI=Java 直读;低频用户操作按需构造,不加缓存),切片语义
 * 单点在 {@link SessionHistoryPageSlicer}——seek 一轮 = 切 {@code [turn, turn+1)}
 * 区间,天然含该轮全部工具往返。seek 结果经 parseServerMessage +
 * MessageJsonConverter 产出与 {@code updateMessages} 同形的前端 JSON,前端
 * HistoryTurn 直接复用主渲染管线。
 */
public final class HistoryTurnDirectoryService {

    /** 全量前端格式消息读取器(provider + sessionId + cwd → messages),注入以便单测与磁盘/Node 解耦。 */
    public interface FullMessageReader {
        List<JsonObject> read(String provider, String sessionId, String cwd);
    }

    private final FullMessageReader reader;

    public HistoryTurnDirectoryService() {
        this(HistoryTurnDirectoryService::readAllMessages);
    }

    HistoryTurnDirectoryService(FullMessageReader reader) {
        if (reader == null) {
            throw new IllegalArgumentException("reader is required");
        }
        this.reader = reader;
    }

    /** 提取整场会话的提问目录(索引 = 全部 human user 轮;前端按 fromTurn 过滤更早部分)。 */
    public List<HistoryPrompt> readIndex(String provider, String sessionId, String cwd) {
        return HistoryPrompt.fromMessages(reader.read(provider, sessionId, cwd));
    }

    /**
     * seek 单轮:切片 {@code [turn, turn+1)} 并转前端 JSON。transcript 变化导致
     * 轮号漂移或目标轮无 user 消息时抛 {@link IllegalStateException},由 handler
     * 统一应答 error(防前端干等超时)。
     */
    public String readTurnJson(String provider, String sessionId, String cwd, int turn) {
        List<JsonObject> all = reader.read(provider, sessionId, cwd);
        SessionHistoryLoadResult slice = SessionHistoryPageSlicer.slice(
                all, sessionId, turn + 1, CodexHistoryPageMode.PREPEND, 1);
        JsonObject info = slice.pageInfo();
        if (info.get(CodexHistoryPageInfoPayloadField.FROM_TURN.wireKey()).getAsInt() != turn
                || slice.messages().isEmpty()) {
            throw new IllegalStateException("History changed: turn " + turn + " no longer exists");
        }
        MessageParser parser = new MessageParser();
        List<ClaudeSession.Message> parsed = new ArrayList<>();
        for (JsonObject row : slice.messages()) {
            ClaudeSession.Message message = parser.parseServerMessage(row);
            if (message != null) {
                parsed.add(message);
            }
        }
        if (parsed.stream().noneMatch(message -> message.type == ClaudeSession.Message.Type.USER)) {
            throw new IllegalStateException("History changed: prompt vanished from turn " + turn);
        }
        return MessageJsonConverter.convertMessagesToJson(parsed);
    }

    /** 静态默认 reader(与分页 handler 同一 provider 路由;白名单校验在调用方)。 */
    static List<JsonObject> readAllMessages(String provider, String sessionId, String cwd) {
        if (ProviderType.CLAUDE.value().equals(provider)) {
            return new ClaudeHistoryService().getSessionMessages(sessionId, cwd);
        }
        if (ProviderType.CODEX.value().equals(provider)) {
            return new CodexHistoryPageReader(new CodexHistoryReader()).readFrontendMessages(sessionId);
        }
        return NativeCliHistoryReaders.forProvider(provider).read(sessionId, cwd);
    }
}
