package com.mcc.webagent.channel.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 纯文本出站清洗工具：
 * QQ / 飞书普通文本消息不渲染 Markdown，本工具在出站前统一剥离模型偶尔遗留的
 * {@code **加粗**}、{@code ### 标题}、{@code [文案](URL)}、{@code `行内代码`} 与代码围栏，
 * 同时严格保护所有 {@code http(s)://} 链接不被误伤。
 *
 * @author mcc
 * @since 2026-12-06
 */
public final class ImPlainTextFormatter {

    private static final Pattern MD_LINK_PATTERN = Pattern.compile("\\[([^\\]\\n]+)]\\((https?://[^)\\s]+)\\)");
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s<>()\\[\\]\"']+");
    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("(?m)^\\s*```[a-zA-Z0-9_-]*\\s*$");
    private static final Pattern HEADING_PATTERN = Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s+");
    private static final Pattern BLOCKQUOTE_PATTERN = Pattern.compile("(?m)^\\s*>\\s?");
    private static final Pattern HR_PATTERN = Pattern.compile("(?m)^\\s*([-*_]){3,}\\s*$");
    private static final Pattern BULLET_PATTERN = Pattern.compile("(?m)^(\\s*)[-*]\\s+");
    private static final Pattern BOLD_STAR_PATTERN = Pattern.compile("\\*\\*([^\\n*]+?)\\*\\*");
    private static final Pattern BOLD_UNDERSCORE_PATTERN = Pattern.compile("__([^\\n_]+?)__");
    private static final Pattern STRIKE_PATTERN = Pattern.compile("~~([^\\n~]+?)~~");
    private static final Pattern INLINE_CODE_PATTERN = Pattern.compile("`([^`\\n]+)`");
    private static final Pattern MULTI_BLANK_LINES_PATTERN = Pattern.compile("\\n{3,}");

    private static final String URL_PLACEHOLDER_PREFIX = "\u0000URL";
    private static final String URL_PLACEHOLDER_SUFFIX = "\u0000";

    private ImPlainTextFormatter() {
    }

    /**
     * 将可能包含 Markdown 标记的模型文本清洗为整洁的 IM 纯文本。
     */
    public static String format(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');

        // 1. 先转换 Markdown 超链接 [文案](URL)，避免链接被后续规则破坏
        text = replaceMarkdownLinks(text);

        // 2. 暂存所有裸 URL，防止链接内的下划线、星号等字符被误剥离
        List<String> protectedUrls = new ArrayList<>();
        Matcher urlMatcher = URL_PATTERN.matcher(text);
        StringBuilder protectedBuf = new StringBuilder(text.length());
        while (urlMatcher.find()) {
            int idx = protectedUrls.size();
            protectedUrls.add(urlMatcher.group());
            urlMatcher.appendReplacement(
                    protectedBuf,
                    Matcher.quoteReplacement(URL_PLACEHOLDER_PREFIX + idx + URL_PLACEHOLDER_SUFFIX));
        }
        urlMatcher.appendTail(protectedBuf);
        text = protectedBuf.toString();

        // 3. 剥离块级与行内 Markdown 语法
        text = CODE_FENCE_PATTERN.matcher(text).replaceAll("");
        text = HR_PATTERN.matcher(text).replaceAll("");
        text = HEADING_PATTERN.matcher(text).replaceAll("");
        text = BLOCKQUOTE_PATTERN.matcher(text).replaceAll("");
        text = BULLET_PATTERN.matcher(text).replaceAll("$1• ");
        text = INLINE_CODE_PATTERN.matcher(text).replaceAll("$1");
        text = BOLD_STAR_PATTERN.matcher(text).replaceAll("$1");
        text = BOLD_UNDERSCORE_PATTERN.matcher(text).replaceAll("$1");
        text = STRIKE_PATTERN.matcher(text).replaceAll("$1");
        // 清理残余不成对的 ** 标记（例如模型输出 "**1️⃣ 标题 **" 这类带空格或跨行断掉的加粗符）
        text = text.replace("**", "");

        // 4. 还原受保护的 URL 并收敛多余空行
        for (int i = 0; i < protectedUrls.size(); i++) {
            text = text.replace(URL_PLACEHOLDER_PREFIX + i + URL_PLACEHOLDER_SUFFIX, protectedUrls.get(i));
        }
        text = MULTI_BLANK_LINES_PATTERN.matcher(text).replaceAll("\n\n");
        return text.trim();
    }

    private static String replaceMarkdownLinks(String input) {
        Matcher matcher = MD_LINK_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder(input.length());
        while (matcher.find()) {
            String label = matcher.group(1).trim();
            String url = matcher.group(2).trim();
            String replacement = label.isEmpty() || label.equals(url) ? url : (label + "：" + url);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
