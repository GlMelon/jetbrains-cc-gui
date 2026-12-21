package com.github.claudecodegui.cli;

import com.github.claudecodegui.session.SessionNegotiatedCapabilities;

import java.util.concurrent.CompletableFuture;

/**
 * CLI 会话多态接口。
 * <p>
 * ClaudeCliSession / CodexCliSession 各实现此接口，
 * CliSessionManager 面向接口容器，消除 provider 专用 Map。
 * <p>
 * 方法签名以两个 CLI session 现有公共方法为准对齐，
 * 确保仅加 implements、不改内部逻辑。
 */
public interface CliSession {

    /**
     * 发送消息到 CLI 进程。
     *
     * @param request  CLI 发送请求
     * @param callback CLI 会话回调
     * @return 异步结果（Void）
     */
    CompletableFuture<Void> send(CliSendRequest request, CliSessionCallback callback);

    /**
     * 中断当前 CLI 进程。
     */
    void interrupt();

    /**
     * 释放 CLI 会话资源（中断进程 + 清理临时文件等）。
     */
    void dispose();

    /** Returns the runtime capability snapshot for this concrete session. */
    default SessionNegotiatedCapabilities capabilities() {
        return SessionNegotiatedCapabilities.unknown();
    }

    /**
     * 尝试把一条排队消息注入当前正在运行的 turn（steer 语义，B1）。
     *
     * <p>接受后最终交付状态经返回的 future 异步结算（delivered = CLI 已吸收进
     * 运行轮或取为后续执行；undelivered = CLI 未消费，可回队列）。future 以
     * 有界时间完成（{@code CliConstants.CLI_STEER_CANCEL_TIMEOUT_MS} 级），
     * 超时按 undelivered 收尾。
     *
     * @return {@code null} = 当前不接受（无活跃轮/通道不支持 steer）——调用方据此
     *         降级为普通队列派发，属非异常的运行态信号
     */
    default CompletableFuture<SteerOutcome> steerQueued(String message) {
        return null;
    }
}
