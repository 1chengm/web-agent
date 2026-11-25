package com.mcc.webagent.common.enums;

import java.util.List;
import java.util.Optional;

/**
 * 对话轮次生命周期状态枚举（对应 {@code chat_turn.status}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum TurnStatusEnum {

    /**
     * 轮次正在后台异步执行。
     */
    RUNNING("RUNNING", false),

    /**
     * M4 预留人工介入（HITL）等待用户输入状态。
     */
    WAITING_INPUT("WAITING_INPUT", false),

    /**
     * 轮次正常执行完成。
     */
    DONE("DONE", true),

    /**
     * 轮次被用户主动停止。
     */
    STOPPED("STOPPED", true),

    /**
     * 轮次因未捕获异常终止。
     */
    ERROR("ERROR", true);

    private static final List<String> ACTIVE_CODES = List.of(RUNNING.code, WAITING_INPUT.code);

    private final String code;
    private final boolean terminal;

    TurnStatusEnum(String code, boolean terminal) {
        this.code = code;
        this.terminal = terminal;
    }

    public String getCode() {
        return code;
    }

    public boolean isTerminal() {
        return terminal;
    }

    public boolean matches(String value) {
        return code.equals(value);
    }

    /**
     * 返回占用单会话活跃轮次唯一约束（{@code uk_turn_active}）的全部非终态状态码列表。
     *
     * @return 不可变活跃状态码列表
     */
    public static List<String> activeStatusCodes() {
        return ACTIVE_CODES;
    }

    /**
     * 判断数据库持久化的轮次状态码是否为终态。
     *
     * @param raw 持久化状态码
     * @return 若为终态返回 {@code true}
     */
    public static boolean isTerminalStatus(String raw) {
        return fromCode(raw).map(TurnStatusEnum::isTerminal).orElse(false);
    }

    /**
     * 根据持久化状态码解析对话轮次状态枚举。
     *
     * @param raw 状态码
     * @return 匹配的枚举
     */
    public static Optional<TurnStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        for (TurnStatusEnum status : values()) {
            if (status.code.equals(raw)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
