package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelIntentActionEnum;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Slow Path 轻量 Router 的不可变决策结果（已经过程序确定性校验）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public record ChannelIntentDecision(
        ChannelIntentActionEnum action,
        Integer targetTaskSeq,
        String confidence,
        List<Integer> clarifyCandidateSeqs,
        String clarifyQuestion) {

    public ChannelIntentDecision {
        action = action != null ? action : ChannelIntentActionEnum.DIRECT_CHAT;
        confidence = (confidence != null && !confidence.isBlank())
                ? confidence.trim().toLowerCase(Locale.ROOT)
                : "medium";
        clarifyCandidateSeqs = clarifyCandidateSeqs != null
                ? List.copyOf(clarifyCandidateSeqs)
                : Collections.emptyList();
    }

    /**
     * 返回保守直通主干 {@code CHAT} 的默认决策。
     */
    public static ChannelIntentDecision directChat() {
        return new ChannelIntentDecision(
                ChannelIntentActionEnum.DIRECT_CHAT,
                null,
                "high",
                Collections.emptyList(),
                null);
    }
}
