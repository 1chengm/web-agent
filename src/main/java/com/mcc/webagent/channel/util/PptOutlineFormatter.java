package com.mcc.webagent.channel.util;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.po.PptDeckPO;

import java.util.List;
import java.util.Locale;

/**
 * 权威 PPT 大纲 IM 纯文本格式化器：直接从 {@code ppt_deck.outline_json} 渲染可读大纲与确认/修改引导文案，
 * 杜绝模型自由复述大纲产生页数或要点幻觉，并在超出 IM 单条长度预算时优雅截断要点。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public final class PptOutlineFormatter {

    private static final int MAX_TOTAL_CHARS = 1800;
    private static final int MAX_KEY_POINTS_PER_SLIDE = 3;
    private static final int MAX_KEY_POINT_CHARS = 60;
    private static final String DEFAULT_THEME_NAME = "米白雅致";
    private static final String FOOTER_GUIDE =
            "\n回复「确认」即可按此大纲生成完整 PPT 并发送 .pptx 文件；"
                    + "如需修改大纲或切换主题（如「换成深蓝科技主题」「把第 3 页改成市场对比」），请直接说明调整意见，或发送 /new 开启新对话。";

    private PptOutlineFormatter() {
    }

    /**
     * 将 {@link PptDeckPO} 中的权威 {@code outlineJson} 格式化为适合飞书/QQ 聊天框阅读的纯文本大纲。
     *
     * @param deck PPT 演示文稿持久化实体
     * @return 可读大纲正文及交互指引
     */
    public static String formatForIm(PptDeckPO deck) {
        if (deck == null || deck.getOutlineJson() == null) {
            return "PPT 大纲已生成。" + FOOTER_GUIDE;
        }
        PptOutlineDTO outline = deck.getOutlineJson();
        String title = resolveTitle(deck, outline);
        List<PptOutlineDTO.SlideOutlineItem> slides = outline.getSlides();
        int totalSlides = slides != null ? slides.size() : 0;

        StringBuilder header = new StringBuilder(128);
        header.append("PPT 大纲已生成：《").append(title).append("》（共 ").append(totalSlides).append(" 页）\n");
        header.append("主题：").append(resolveThemeDisplayName(deck.getThemeId())).append('\n');
        if (outline.getSubtitle() != null && !outline.getSubtitle().isBlank()) {
            header.append("副标题：").append(outline.getSubtitle().trim()).append('\n');
        }

        if (slides == null || slides.isEmpty()) {
            return header.append(FOOTER_GUIDE).toString();
        }

        int bodyBudget = MAX_TOTAL_CHARS - header.length() - FOOTER_GUIDE.length() - 32;
        StringBuilder body = new StringBuilder(Math.min(bodyBudget + 64, 1600));
        boolean compactMode = false;

        for (int i = 0; i < slides.size(); i++) {
            PptOutlineDTO.SlideOutlineItem slide = slides.get(i);
            if (slide == null) {
                continue;
            }
            int pageNo = slide.getPageIndex() > 0 ? slide.getPageIndex() : (i + 1);
            String slideTitle = (slide.getTitle() != null && !slide.getTitle().isBlank())
                    ? slide.getTitle().trim()
                    : ("第 " + pageNo + " 页");

            StringBuilder slideBuf = new StringBuilder(160);
            slideBuf.append('\n').append(pageNo).append(". ").append(slideTitle);

            if (!compactMode && slide.getKeyPoints() != null && !slide.getKeyPoints().isEmpty()) {
                int added = 0;
                for (String kp : slide.getKeyPoints()) {
                    if (kp == null || kp.isBlank()) {
                        continue;
                    }
                    if (added >= MAX_KEY_POINTS_PER_SLIDE) {
                        slideBuf.append("\n   - …");
                        break;
                    }
                    slideBuf.append("\n   - ").append(truncatePoint(kp.trim()));
                    added++;
                }
            }

            if (body.length() + slideBuf.length() > bodyBudget) {
                if (!compactMode) {
                    compactMode = true;
                    // 仅保留页标题尝试继续写入
                    String titleOnly = "\n" + pageNo + ". " + slideTitle;
                    if (body.length() + titleOnly.length() <= bodyBudget) {
                        body.append(titleOnly);
                        continue;
                    }
                }
                int remaining = slides.size() - i;
                body.append("\n…（其余 ").append(remaining).append(" 页已省略）");
                break;
            }
            body.append(slideBuf);
        }

        return header.append(body).append('\n').append(FOOTER_GUIDE).toString();
    }

    static String resolveThemeDisplayName(String themeId) {
        if (themeId == null || themeId.isBlank()) {
            return DEFAULT_THEME_NAME;
        }
        return switch (themeId.trim().toLowerCase(Locale.ROOT)) {
            case "editorial" -> DEFAULT_THEME_NAME;
            case "corporate" -> "商务钴蓝";
            case "minimal" -> "极简素墨";
            case "dark" -> "深蓝科技";
            default -> themeId.trim();
        };
    }

    private static String resolveTitle(PptDeckPO deck, PptOutlineDTO outline) {
        if (outline.getTitle() != null && !outline.getTitle().isBlank()) {
            return outline.getTitle().trim();
        }
        if (deck.getTitle() != null && !deck.getTitle().isBlank()) {
            return deck.getTitle().trim();
        }
        return "未命名演示文稿";
    }

    private static String truncatePoint(String text) {
        if (text.length() <= MAX_KEY_POINT_CHARS) {
            return text;
        }
        return text.substring(0, MAX_KEY_POINT_CHARS - 1) + "…";
    }
}
