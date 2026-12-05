package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;

/**
 * 内部轮次执行终态回调结果载体（仅基于本轮 {@code blocks} 扫描提取产物状态，杜绝跨轮误发旧产物）。
 *
 * @param conversationId         会话 ID
 * @param turnId                 轮次 ID
 * @param mode                   会话执行模式枚举
 * @param finalStatus            轮次终态（{@code DONE / STOPPED / ERROR}）
 * @param errorCode              异常类型简称（正常结束为 {@code null}）
 * @param assistantText          本轮助手主文本回复内容拼接
 * @param builtSiteIdInTurn      本轮成功构建就绪的站点 ID（仅本轮产出 {@code web_app && ready} 时非空）
 * @param builtSiteVersionInTurn 本轮成功构建就绪的预览版本号（仅本轮产出 {@code web_app && ready} 时非空）
 * @param pptArtifactIdInTurn    本轮触发大纲或成品渲染的 PPT 产物 ID（仅本轮产出 {@code ppt} 块时非空）
 * @param pptStageInTurn         本轮 PPT 产物阶段（严格区分 {@code "outline"} 与 {@code "ready"}；纯文字追问为 {@code null}）
 * @author web-agent
 * @since 2026-12-05
 */
public record TurnCompletionResult(
        Long conversationId,
        Long turnId,
        AgentModeEnum mode,
        TurnStatusEnum finalStatus,
        String errorCode,
        String assistantText,
        Long builtSiteIdInTurn,
        Integer builtSiteVersionInTurn,
        Long pptArtifactIdInTurn,
        String pptStageInTurn) {
}
