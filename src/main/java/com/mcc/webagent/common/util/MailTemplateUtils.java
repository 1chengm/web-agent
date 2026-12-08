package com.mcc.webagent.common.util;

import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.model.dto.MailMessageDTO;
import com.mcc.webagent.model.param.VerificationMailParam;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * 邮箱验证码美化模板渲染工具类。
 * 采用邮件客户端全兼容的内联样式与表格布局（兼容 QQ 邮箱、网易邮箱、Gmail、Apple Mail 与 Outlook），
 * 与 Epsilon Furrow 暖纸墨线视觉系统保持一致。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public final class MailTemplateUtils {

    private static final String DEFAULT_BRAND = "Epsilon";
    private static final String DEFAULT_SITE_URL = "https://www.epsilon.beauty";
    private static final String DEFAULT_LOGO_PATH = "/epsilon-logo.png";

    private MailTemplateUtils() {
    }

    /**
     * 根据验证码模板参数构造包含纯文本与品牌化 HTML 正文的 {@link MailMessageDTO}。
     */
    public static MailMessageDTO buildVerificationMail(VerificationMailParam param) {
        MailPurposeEnum purpose = param.getPurpose();
        String brand = StringUtils.hasText(param.getBrandName()) ? param.getBrandName().trim() : DEFAULT_BRAND;
        String siteUrl = normalizeSiteUrl(param.getSiteUrl());
        String displayDomain = extractDisplayDomain(siteUrl);
        String logoUrl = resolveLogoUrl(param.getLogoUrl(), siteUrl);
        int minutes = Math.max(1, param.getTtlSeconds() / 60);
        String scene = purpose != null ? purpose.getDisplayName() : "身份验证";
        String code = param.getCode() != null ? param.getCode().trim() : "";

        String subject = "[" + brand + "] " + scene + "验证码：" + code;
        String textBody = String.format(
                "您好，您正在 %s 进行「%s」操作，本次邮箱验证码为：%s，有效期 %d 分钟，仅限本次使用。%n"
                        + "为了您的账号安全，请勿向任何人泄露验证码。如非本人操作，请忽略此邮件。%n%n"
                        + "官方网站：%s",
                brand, scene, code, minutes, siteUrl);

        String htmlBody = buildHtmlBody(brand, scene, code, minutes, siteUrl, displayDomain, logoUrl);
        return MailMessageDTO.builder()
                .to(param.getTo())
                .subject(subject)
                .textBody(textBody)
                .htmlBody(htmlBody)
                .purpose(purpose)
                .code(code)
                .build();
    }

    private static String buildHtmlBody(
            String brand,
            String scene,
            String code,
            int minutes,
            String siteUrl,
            String displayDomain,
            String logoUrl) {
        String safeBrand = HtmlUtils.htmlEscape(brand);
        String safeScene = HtmlUtils.htmlEscape(scene);
        String safeCode = HtmlUtils.htmlEscape(code);
        String safeSiteUrl = HtmlUtils.htmlEscape(siteUrl);
        String safeDomain = HtmlUtils.htmlEscape(displayDomain);
        String safeLogoUrl = HtmlUtils.htmlEscape(logoUrl);

        return "<!DOCTYPE html>"
                + "<html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0\">"
                + "<title>" + safeBrand + " 邮箱验证码</title></head>"
                + "<body style=\"margin:0;padding:0;background-color:#F4F1E8;"
                + "font-family:'Red Hat Text',-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;"
                + "color:#1C1A17;-webkit-font-smoothing:antialiased;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"background-color:#F4F1E8;padding:32px 16px;\">"
                + "<tr><td align=\"center\">"

                // Furrow 实体手账卡片容器（1px 近黑墨边 + 14px 圆角）
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"max-width:540px;background-color:#FEFDFB;border:1px solid #1C1A17;"
                + "border-radius:14px;overflow:hidden;\">"

                // 近黑墨色顶栏（仅展示 Epsilon 品牌标识与简介，无重复场景胶囊）
                + "<tr><td style=\"background-color:#1C1A17;padding:24px 32px;border-bottom:3px solid #F06423;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td valign=\"middle\" width=\"52\" style=\"padding-right:12px;\">"
                + "<a href=\"" + safeSiteUrl + "\" target=\"_blank\" rel=\"noopener noreferrer\" "
                + "style=\"text-decoration:none;display:inline-block;\">"
                + "<img src=\"" + safeLogoUrl + "\" width=\"40\" height=\"40\" alt=\"ε\" "
                + "style=\"display:block;width:40px;height:40px;border-radius:8px;"
                + "border:1px solid #3A3631;background-color:#F4F1E8;color:#1C1A17;"
                + "font-size:20px;font-weight:700;text-align:center;line-height:40px;\">"
                + "</a></td>"
                + "<td valign=\"middle\">"
                + "<a href=\"" + safeSiteUrl + "\" target=\"_blank\" rel=\"noopener noreferrer\" "
                + "style=\"text-decoration:none;color:#FEFDFB;font-size:19px;font-weight:600;letter-spacing:-0.3px;\">"
                + safeBrand + "</a>"
                + "<div style=\"margin-top:3px;font-size:12px;color:#B5AFA6;\">创意对话、网页与演示文稿工作台</div>"
                + "</td>"
                + "</tr></table>"
                + "</td></tr>"

                // 主体说明 + Furrow 暖纸验证码框
                + "<tr><td style=\"padding:28px 32px 24px 32px;background-color:#FEFDFB;\">"
                + "<p style=\"margin:0 0 20px 0;font-size:15px;line-height:1.7;color:#3B3732;\">"
                + "您好，您正在 <strong style=\"color:#1C1A17;\">" + safeBrand + "</strong> 进行"
                + "<strong style=\"color:#1C1A17;\">「" + safeScene + "」</strong>操作，请使用下方验证码完成身份验证："
                + "</p>"

                // 暖牛皮纸验证码卡片
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"background-color:#F4F1E8;border:1px solid #D9D4C8;border-radius:10px;\">"
                + "<tr><td align=\"center\" style=\"padding:24px 20px 20px 20px;\">"
                + "<div style=\"font-family:'Red Hat Mono','SFMono-Regular',Consolas,'Liberation Mono',Menlo,monospace;"
                + "font-size:36px;font-weight:700;letter-spacing:10px;padding-left:10px;"
                + "color:#1C1A17;line-height:1.2;\">" + safeCode + "</div>"
                + "<div style=\"margin-top:12px;\">"
                + "<span style=\"display:inline-block;padding:4px 10px;border-radius:6px;"
                + "background-color:#E3F0E6;color:#265C36;font-size:12px;font-weight:500;\">"
                + "验证码 " + minutes + " 分钟内有效，仅限本次使用"
                + "</span>"
                + "</div>"
                + "</td></tr></table>"

                // 安全提示（橘红竖线）
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"margin-top:20px;background-color:#F7F5EE;border-left:3px solid #F06423;border-radius:6px;\">"
                + "<tr><td style=\"padding:12px 14px;font-size:13px;line-height:1.6;color:#5C574F;\">"
                + "为了保护您的账号安全，请勿将此验证码泄露给任何人。如果这不是您本人的操作，请放心忽略本邮件。"
                + "</td></tr></table>"
                + "</td></tr>"

                // 底部：仅保留官方网站链接与自动发送说明
                + "<tr><td style=\"padding:18px 32px 22px 32px;background-color:#F4F1E8;border-top:1px solid #E2DDD1;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">"
                + "<tr><td style=\"font-size:13px;color:#5C574F;line-height:1.6;\">"
                + "官方网站："
                + "<a href=\"" + safeSiteUrl + "\" target=\"_blank\" rel=\"noopener noreferrer\" "
                + "style=\"color:#1C1A17;font-weight:600;text-decoration:underline;text-underline-offset:3px;\">"
                + safeDomain + "</a>"
                + "</td></tr>"
                + "<tr><td style=\"padding-top:8px;font-size:11.5px;color:#857E74;line-height:1.5;\">"
                + "此邮件由 " + safeBrand + " 系统自动发送，请勿直接回复。"
                + "</td></tr>"
                + "</table>"
                + "</td></tr>"

                + "</table>"
                + "</td></tr></table>"
                + "</body></html>";
    }

    private static String normalizeSiteUrl(String rawSiteUrl) {
        if (!StringUtils.hasText(rawSiteUrl)) {
            return DEFAULT_SITE_URL;
        }
        String trimmed = rawSiteUrl.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String resolveLogoUrl(String rawLogoUrl, String normalizedSiteUrl) {
        if (StringUtils.hasText(rawLogoUrl)) {
            return rawLogoUrl.trim();
        }
        return normalizedSiteUrl + DEFAULT_LOGO_PATH;
    }

    private static String extractDisplayDomain(String normalizedSiteUrl) {
        if (normalizedSiteUrl.startsWith("https://")) {
            return normalizedSiteUrl.substring("https://".length());
        }
        if (normalizedSiteUrl.startsWith("http://")) {
            return normalizedSiteUrl.substring("http://".length());
        }
        return normalizedSiteUrl;
    }
}
