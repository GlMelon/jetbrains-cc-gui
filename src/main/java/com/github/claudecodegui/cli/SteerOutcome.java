package com.github.claudecodegui.cli;

/**
 * steer（B1 mid-turn 注入）的最终交付结算。
 * <p>
 * delivered = CLI 已消费注入（运行轮吸收或取为后续执行）；undelivered = CLI
 * 未消费（cancel 确认/超时），消息可回队列。reason 为诊断文本（日志用），
 * 不直接上屏。
 *
 * @param delivered 是否已交付 CLI
 * @param reason    结算依据（delivered_reason/undelivered_reason 词汇，见各通道实现）
 */
public record SteerOutcome(boolean delivered, String reason) {

    public static SteerOutcome delivered(String reason) {
        return new SteerOutcome(true, reason);
    }

    public static SteerOutcome undelivered(String reason) {
        return new SteerOutcome(false, reason);
    }
}
