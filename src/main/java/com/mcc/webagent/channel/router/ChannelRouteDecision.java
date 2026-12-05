package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelRouteActionEnum;

import java.util.Collections;
import java.util.List;

/**
 * IM 渠道统一不可变路由决策对象（由 {@link ChannelRouter} 唯一产出）。
 *
 * @param action            路由动作枚举（非空，缺省 {@link ChannelRouteActionEnum#DIRECT_CHAT}）
 * @param argument          提取后的指令参数或正文内容（非空，缺省空串）
 * @param targetTaskSeq     命中的目标任务短编号（{@code CONTINUE_TASK} / {@code PUBLISH_WEB_APP} 时可选）
 * @param clarifyCandidates 歧义候选任务编号列表（{@code CLARIFY} 时至少 2 项）
 * @param clarifyQuestion   歧义反问文案（可选）
 * @param clarifyAction     歧义确认后待执行的原动作（{@code CONTINUE_TASK} / {@code PUBLISH_WEB_APP} / {@code STOP_TASK}，仅 {@code CLARIFY} 有效）
 * @author web-agent
 * @since 2026-12-06
 */
public record ChannelRouteDecision(
        ChannelRouteActionEnum action,
        String argument,
        Integer targetTaskSeq,
        List<Integer> clarifyCandidates,
        String clarifyQuestion,
        ChannelRouteActionEnum clarifyAction) {

    public ChannelRouteDecision {
        action = action != null ? action : ChannelRouteActionEnum.DIRECT_CHAT;
        argument = argument != null ? argument : "";
        clarifyCandidates = clarifyCandidates != null ? List.copyOf(clarifyCandidates) : Collections.emptyList();
        if (action == ChannelRouteActionEnum.CLARIFY) {
            clarifyAction = (clarifyAction == ChannelRouteActionEnum.PUBLISH_WEB_APP
                    || clarifyAction == ChannelRouteActionEnum.STOP_TASK)
                    ? clarifyAction
                    : ChannelRouteActionEnum.CONTINUE_TASK;
        }
    }

    public static ChannelRouteDecision of(ChannelRouteActionEnum action) {
        return new ChannelRouteDecision(action, "", null, Collections.emptyList(), null, null);
    }

    public static ChannelRouteDecision of(ChannelRouteActionEnum action, String argument) {
        return new ChannelRouteDecision(action, argument, null, Collections.emptyList(), null, null);
    }

    public static ChannelRouteDecision continueTask(Integer targetTaskSeq, String argument) {
        return new ChannelRouteDecision(
                ChannelRouteActionEnum.CONTINUE_TASK, argument, targetTaskSeq, Collections.emptyList(), null, null);
    }

    public static ChannelRouteDecision publishWebApp(Integer targetTaskSeq, String argument) {
        return new ChannelRouteDecision(
                ChannelRouteActionEnum.PUBLISH_WEB_APP, argument, targetTaskSeq, Collections.emptyList(), null, null);
    }

    public static ChannelRouteDecision stopTask(Integer targetTaskSeq, String argument) {
        return new ChannelRouteDecision(
                ChannelRouteActionEnum.STOP_TASK, argument, targetTaskSeq, Collections.emptyList(), null, null);
    }

    public static ChannelRouteDecision clarify(
            List<Integer> candidates,
            String question,
            ChannelRouteActionEnum clarifyAction) {
        return new ChannelRouteDecision(
                ChannelRouteActionEnum.CLARIFY, "", null, candidates, question, clarifyAction);
    }

    public static ChannelRouteDecision clarify(List<Integer> candidates, String question) {
        return clarify(candidates, question, ChannelRouteActionEnum.CONTINUE_TASK);
    }

    public static ChannelRouteDecision directChat(String rawText) {
        return new ChannelRouteDecision(
                ChannelRouteActionEnum.DIRECT_CHAT, rawText, null, Collections.emptyList(), null, null);
    }
}
