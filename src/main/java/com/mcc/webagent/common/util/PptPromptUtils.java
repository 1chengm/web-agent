package com.mcc.webagent.common.util;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;

import java.util.List;

/**
 * PPT 结构化大纲、单页生成、单页改写与溢出自纠 Prompt 拼装纯静态工具类（无状态、不注册 Bean）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public final class PptPromptUtils {

    private PptPromptUtils() {
    }

    public static String buildOutlineSystemPrompt() {
        return """
                你是一名资深商业演示与信息架构专家。请严格只输出一个合法 JSON 对象（不要输出额外解释），格式如下：
                {
                  "title": "演示文稿总标题",
                  "subtitle": "副标题",
                  "audience": "目标听众",
                  "tone": "表达基调",
                  "slides": [
                    {
                      "pageIndex": 1,
                      "title": "本页标题",
                      "layoutHint": "cover|single-bullets|two-column|three-column|kpi-row-body|chart-left-insights|table-full|image-right|timeline|summary-callout",
                      "keyPoints": ["精炼要点1", "精炼要点2", "精炼要点3"],
                      "visualHint": "图表/表格/配图建议",
                      "sourceRefs": ["S1:1"]
                    }
                  ]
                }
                规则：每页要点控制在 2~4 条，结构清晰、层次递进，首尾页完整。
                """;
    }

    public static String buildOutlineUserPrompt(
            String topic,
            int targetSlides,
            PptThemeDTO theme,
            String presetSummary,
            List<PptSourceSectionDTO> sections) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("主题与需求：").append(topic).append('\n');
        sb.append("建议页数：").append(targetSlides).append(" 页\n");
        sb.append("视觉主题：").append(theme.getName()).append("（").append(theme.getDescription()).append("）\n");
        sb.append("可选版式提示：\n").append(presetSummary != null ? presetSummary : "");
        if (sections != null && !sections.isEmpty()) {
            sb.append("\n参考文档摘要（请在对应页的 sourceRefs 中引用编号）：\n");
            for (PptSourceSectionDTO s : sections) {
                sb.append("[").append(s.getSectionRef()).append("] ").append(s.getHeading())
                        .append("：").append(s.getContent()).append('\n');
            }
        }
        return sb.toString();
    }

    public static String buildSlideSystemPrompt() {
        return """
                你是一名专业 PPT 内容与 Flex 视觉排版工程师。请严格只输出一个合法 JSON 对象（禁止输出解释文字），格式如下：
                {
                  "pageIndex": 1,
                  "title": "页面主标题",
                  "speakerNotes": "讲者口播备注（2-3句话）",
                  "layoutTree": {
                    "type": "row|column|block",
                    "gapPt": 16,
                    "ratios": [1.0, 1.0],
                    "children": [{"type": "block", "blockId": "b1"}, {"type": "block", "blockId": "b2"}]
                  },
                  "blocks": [
                    {"id": "b1", "type": "text|bullets|kpi|table|chart|image|callout|timeline", "title": "块标题", "text": "...", "items": ["..."], "kpiValue": "42%", "kpiLabel": "同比增长", "kpiNote": "说明", "headers": ["列1","列2"], "rows": [["值1","值2"]], "chartType": "bar|column|line|pie", "chartTitle": "图表标题", "categories": ["Q1","Q2"], "series": [{"name":"系列1","values":[10,20]}], "imagePrompt": "画面描述", "imageCaption": "图注"}
                  ]
                }
                严格排版规则：
                1. layoutTree 最大嵌套深度 <= 3，所有叶子 blockId 必须与 blocks[].id 精确对应。
                2. 控制文字密度防止溢出：单页总字数 <= 220 字，单个 bullets 块 <= 5 条，每条 <= 32 字。
                3. 仅在有真实数据对比时使用 chart（chartType 仅限 bar/column/line/pie）或 table。
                4. 当包含 image 块时，imagePrompt 必须写 55~95 字的高完成度中文视觉美术指令：
                   - 严禁出现“细线框 / 极细线条 / 空框 / 缩略图 / 大面积留白 / 无任何文字 / 无多余装饰”等简陋线框描述！
                   - 若是架构/原理/内存分区/流程图：明确描述「现代商业信息图风格、饱和协调的实色圆角卡片模块、精致矢量图标、清晰彩色流向箭头」，并逐一列出图中每个核心模块要标注的准确简体中文名称。
                   - 若是封面/愿景/概念插画：明确描述「高级 2.5D 等距立体插画或精致玻璃拟态/杂志商业插画、具体主体元素、饱满构图与柔和棚拍光影层次」。
                """;
    }

    public static String buildSlideUserPrompt(
            PptDeckPO deck,
            PptOutlineDTO.SlideOutlineItem item,
            PptThemeDTO theme,
            String instruction) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("演示文稿总标题：").append(deck.getTitle()).append('\n');
        sb.append("当前页码：第 ").append(item.getPageIndex()).append(" 页\n");
        sb.append("本页标题：").append(item.getTitle()).append('\n');
        if (item.getLayoutHint() != null && !item.getLayoutHint().isBlank()) {
            sb.append("推荐版式：").append(item.getLayoutHint()).append('\n');
        }
        if (item.getVisualHint() != null && !item.getVisualHint().isBlank()) {
            sb.append("视觉建议：").append(item.getVisualHint()).append('\n');
        }
        if (item.getKeyPoints() != null && !item.getKeyPoints().isEmpty()) {
            sb.append("核心要点：").append(String.join("；", item.getKeyPoints())).append('\n');
        }
        if (instruction != null && !instruction.isBlank()) {
            sb.append("用户补充要求：").append(instruction).append('\n');
        }
        sb.append("主题风格：").append(theme.getName()).append('\n');
        sb.append(formatSourceContext(deck.getSourceSummary(), item.getSourceRefs()));
        return sb.toString();
    }

    public static String buildSlideRewriteUserPrompt(
            PptDeckPO deck,
            PptSlideDTO existingSlide,
            String existingJson,
            PptOutlineDTO.SlideOutlineItem outlineItem,
            PptThemeDTO theme,
            String instruction) {
        return "请根据用户修改意见重写第 " + existingSlide.getPageIndex() + " 页幻灯片，输出合法 JSON。\n"
                + "当前页面 JSON：\n" + existingJson + "\n"
                + "修改指令：" + (instruction != null ? instruction : "优化排版与表达") + "\n"
                + "当前主题：" + theme.getName() + "（" + theme.getId() + "）\n"
                + formatSourceContext(deck.getSourceSummary(), outlineItem != null ? outlineItem.getSourceRefs() : null);
    }

    public static String buildSlideRepairPrompt(
            PptOutlineDTO.SlideOutlineItem item, String previousRaw, List<String> issues) {
        return "上一版第 " + (item != null ? item.getPageIndex() : 1) + " 页 JSON 存在以下质检问题，请精简文案、减少条目并重新输出合法 JSON：\n"
                + String.join("\n", issues) + "\n\n上一版输出：\n" + (previousRaw != null ? previousRaw : "");
    }

    public static String formatSourceContext(List<PptSourceSectionDTO> allSections, List<String> refs) {
        if (allSections == null || allSections.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n参考资料摘录：\n");
        int included = 0;
        for (PptSourceSectionDTO sec : allSections) {
            boolean matches = refs == null || refs.isEmpty() || refs.contains(sec.getSectionRef());
            if (matches) {
                sb.append("[").append(sec.getSectionRef()).append("] ").append(sec.getHeading())
                        .append("：").append(sec.getContent()).append('\n');
                included++;
                if (included >= 6) {
                    break;
                }
            }
        }
        return included > 0 ? sb.toString() : "";
    }
}
