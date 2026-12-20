package com.mcc.webagent.channel.util;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * IM 渠道用户可见交互文案纯模板工具类（零 Spring Bean 依赖）：
 * 统一收口帮助卡片、绑定引导、群权限拦截、大纲保护、重任务 ACK、歧义反问选项等文案渲染。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public final class ChannelReplyTemplates {

    private ChannelReplyTemplates() {
    }

    public static String helpText(ChannelChatScopeEnum scope, String publicBaseUrl) {
        String intro = scope == ChannelChatScopeEnum.GROUP
                ? "我是 Epsilon AI 群聊协作助手！直接 @我 自然语言交流或创作，也可用以下快捷指令：\n"
                : "我是 Epsilon AI 助手！直接自然语言对话、做 PPT 或建网页，也可用以下快捷指令：\n";
        return intro
                + "• /ppt <主题>：快速创建演示文稿（先出大纲，回复「确认」生成完整 .pptx）\n"
                + "• /task <需求>：执行脚本/数据分析/Skill 技能交付文件，或按需构建网页应用预览版\n"
                + "• /tasks：查看当前聊天窗口近期任务与编号（可直接回复 #编号 续改）\n"
                + "• /publish [#编号]：一键发布网页应用并获取免登公开链接\n"
                + "• /stop [#编号]：立即停止正在运行中的后台任务\n"
                + "• /new：重置对话并归档当前任务列表\n"
                + "• /bind <8位绑定码>：绑定或无缝切换 Epsilon 账号\n"
                + "• /help：查看本帮助\n"
                + "• 文件分析：私聊可直接发 PDF/Word/Excel/CSV 后再说需求；飞书群聊支持先发文件再引用回复 @我\n"
                + "Web 工作台：" + publicBaseUrl;
    }

    public static String stagedDocumentsAck(List<String> filenames) {
        String names = (filenames != null && !filenames.isEmpty())
                ? String.join("、", filenames)
                : "文件";
        return "已收到文件「" + names + "」（暂存 10 分钟，可继续补充发送其他文件）。\n"
                + "请直接告诉我处理需求，例如：总结要点、提取数据画图，或输入 /ppt 生成演示文稿。";
    }

    public static String dmBindGuide(String publicBaseUrl) {
        return "请先绑定你的 Epsilon 账号后使用：\n"
                + "1. 登录 " + publicBaseUrl + " → 个人中心 → 账号安全\n"
                + "2. 点击生成 8 位绑定码\n"
                + "3. 在此回复：/bind <8位绑定码>";
    }

    public static String bindSuccess(ChannelChatScopeEnum scope, ChannelBindConsumeResultDTO result) {
        String displayName = StringUtils.hasText(result.nickname()) ? result.nickname().trim() : "Epsilon 用户";
        if (result.switchedFromPrevious()) {
            return "已成功切换绑定至 Epsilon 账号「" + displayName + "」。";
        }
        if (scope == ChannelChatScopeEnum.GROUP) {
            return "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以在群内直接自然语言或使用 /ppt、/task 协同创作！";
        }
        return "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以直接对话，或发送 /ppt <主题>、/task <需求>！";
    }

    public static String groupUnboundPermissionDenied(
            boolean boundAccountDisabled,
            String featureName,
            String actionDesc,
            String publicBaseUrl) {
        if (boundAccountDisabled) {
            return "你绑定的 Epsilon 账号当前已停用或不可用，暂无法使用" + featureName + "，请联系管理员。";
        }
        return "群聊" + actionDesc + "需先绑定 Epsilon 账号：\n"
                + "请打开 " + publicBaseUrl
                + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。";
    }

    public static String outlineProtectionForUnbound(boolean boundAccountDisabled) {
        if (boundAccountDisabled) {
            return "你绑定的 Epsilon 账号当前已停用或不可用，暂无法操作群聊 PPT，请联系管理员。";
        }
        return "当前群正处于 PPT 大纲确认中，请先回复 /bind <绑定码> 绑定账号参与协作，或由已绑定成员发送 /new 切回普通对话。";
    }

    public static String heavyTaskAck(ChannelTaskPO task, String modeCode, boolean continuingTask) {
        String seqTag = (task != null && task.getTaskSeq() != null) ? ("任务 #" + task.getTaskSeq()) : "";
        if (AgentModeEnum.TASK.matches(modeCode)) {
            if (continuingTask && !seqTag.isEmpty()) {
                return "已收到，正在继续处理" + seqTag + "，完成后第一时间发给你…";
            }
            return !seqTag.isEmpty()
                    ? "已收到，已为你开启" + seqTag + "，正在执行任务，完成后第一时间发给你…"
                    : "已收到，正在为你执行任务，完成后第一时间发给你…";
        }
        if (continuingTask && !seqTag.isEmpty()) {
            return "已收到，正在继续处理" + seqTag + "的 PPT，完成后第一时间发给你…";
        }
        return !seqTag.isEmpty()
                ? "已收到，已为你开启" + seqTag + "，正在处理 PPT，完成后第一时间发给你…"
                : "已收到，正在为你处理 PPT，完成后第一时间发给你…";
    }

    public static String clarifyOptions(String question, List<ChannelTaskPO> candidateTasks, long ttlSeconds) {
        String safeQuestion = StringUtils.hasText(question) ? question.trim() : "当前有多个候选任务，请问你要操作哪一个？";
        StringBuilder reply = new StringBuilder(256);
        reply.append(safeQuestion)
                .append("（").append(ttlSeconds).append(" 秒内直接回复编号如 #")
                .append(candidateTasks.get(0).getTaskSeq())
                .append(" 或 ").append(candidateTasks.get(0).getTaskSeq()).append(" 即可继续）\n");
        for (ChannelTaskPO task : candidateTasks) {
            String modeLabel = AgentModeEnum.TASK.matches(task.getMode()) ? "Task" : "PPT";
            String statusLabel = ChannelTaskStatusEnum.fromCode(task.getStatus())
                    .map(ChannelTaskStatusEnum::getDisplayLabel)
                    .orElse("处理中");
            reply.append('#').append(task.getTaskSeq())
                    .append(" [").append(modeLabel).append("] ")
                    .append(resolveTaskDisplayTitle(task, null, "未命名任务"))
                    .append(" · ").append(statusLabel).append('\n');
        }
        return reply.toString().trim();
    }

    public static String bareTaskSeqUsageHint(ChannelTaskPO task) {
        boolean isTask = AgentModeEnum.TASK.matches(task.getMode());
        String modeLabel = isTask ? "Task" : "PPT";
        String title = resolveTaskDisplayTitle(task, null, "未命名任务");
        String hint = isTask
                ? "请在 #" + task.getTaskSeq() + " 后附上修改或追加需求（例如：#" + task.getTaskSeq()
                        + " 把图表改成柱状图），若已生成网页预览可发送 /publish #" + task.getTaskSeq() + " 一键发布。"
                : "请在 #" + task.getTaskSeq() + " 后附上修改需求（例如：#" + task.getTaskSeq()
                        + " 换成深蓝科技主题），或回复「确认」生成完整 PPT。";
        return "已定位任务 #" + task.getTaskSeq() + " [" + modeLabel + "] " + title + "。\n" + hint;
    }

    public static String resolveTaskDisplayTitle(ChannelTaskPO task, String fallbackConvTitle, String defaultTitle) {
        if (task != null && StringUtils.hasText(task.getTitle())) {
            return task.getTitle().trim();
        }
        if (StringUtils.hasText(fallbackConvTitle)) {
            return fallbackConvTitle.trim();
        }
        return defaultTitle;
    }
}
