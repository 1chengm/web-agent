package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 网页应用模式（{@code WEB_APP}）IM 终态交付策略：
 * 按 DM（附工作台 {@code /c/{convId}}）与群聊（绝不下发 403 工作台链接）渲染预览卡片，
 * 并同步回填 {@code channel_task} 与 {@code PREVIEW_READY} 控制面事件。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebAppDeliveryStrategy implements ChannelDeliveryStrategy {

    private final WebAgentProperties properties;
    private final ChannelTaskManager channelTaskManager;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.WEB_APP;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        TurnCompletionResult result = ctx.result();
        ChannelTaskPO task = ctx.task();
        String baseText = StringUtils.hasText(result.assistantText())
                ? result.assistantText()
                : "网页应用预览版已构建完成。";
        if (result.builtSiteVersionInTurn() == null) {
            ctx.replyText(baseText);
            return;
        }

        int ver = result.builtSiteVersionInTurn();
        String seqTag = (task != null && task.getTaskSeq() != null) ? ("【任务 #" + task.getTaskSeq() + "】") : "";
        String publishHint = (task != null && task.getTaskSeq() != null)
                ? ("/publish #" + task.getTaskSeq() + "（或直接回复 /publish）")
                : "/publish";

        if (ctx.group()) {
            ctx.replyText(baseText
                    + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                    + "已绑定成员回复 " + publishHint + " 即可一键发布获取全群免登访问链接！");
        } else {
            String workbenchUrl = properties.getChannel().resolvePublicBaseUrl() + "/c/" + result.conversationId();
            ctx.replyText(baseText
                    + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                    + "直接回复 " + publishHint + " 即可一键发布获取免登公开链接；\n"
                    + "工作台预览与编辑：" + workbenchUrl);
        }

        String briefHighlight = extractCompactSnippet(baseText, 64);
        String summary = StringUtils.hasText(briefHighlight)
                ? ("预览版 v" + ver + " 已就绪（尚未发布）：" + briefHighlight)
                : ("预览版 v" + ver + " 已就绪（尚未发布）");
        channelTaskManager.recordMilestone(
                task, result.conversationId(), ChannelTaskStatusEnum.PREVIEW, null, summary, null,
                ChannelTaskEventTypeEnum.PREVIEW_READY);
        log.info("IM WebApp 预览版交付完成：channel={}, convId={}, taskSeq={}, version={}",
                ctx.inbound().getChannelType().getCode(), result.conversationId(),
                task != null ? task.getTaskSeq() : null, ver);
    }

    private static String extractCompactSnippet(String rawText, int maxLen) {
        if (!StringUtils.hasText(rawText)) {
            return "";
        }
        String singleLine = rawText.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= maxLen) {
            return singleLine;
        }
        return singleLine.substring(0, Math.max(1, maxLen - 1)) + "…";
    }
}
