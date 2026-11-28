package com.mcc.webagent.strategy;

import com.mcc.webagent.model.dto.PptThemeDTO;

import java.util.List;
import java.util.Optional;

/**
 * PPT 配图解析策略接口（对应 DAG 的 {@code IMAGES} 阶段）：
 * 默认由 {@link QwenImageProvider} 并发调用千问图像模型（{@code qwen-image-3.0-pro}），
 * 失败或关闭时优雅降级为 {@link com.mcc.webagent.manager.PptxRenderManager} 绘制的主题色原生矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public interface PptImageProvider {

    /**
     * 解析后的位图资源载荷。
     *
     * @param bytes       图片字节数组
     * @param contentType MIME 类型（如 {@code image/png}、{@code image/jpeg}）
     * @param caption     可选图注
     */
    record ImageAsset(byte[] bytes, String contentType, String caption) {
    }

    /**
     * 带完整演示文稿与单页业务上下文的生图提示入参，防止生成脱离语境的空洞抽象图。
     */
    record ImagePromptContext(
            String deckTitle,
            String slideTitle,
            List<String> slideKeyPoints,
            String imageCaption,
            String imagePrompt) {
    }

    /**
     * 根据画面描述与主题解析配图字节；返回 {@link Optional#empty()} 时表示走主题色原生矢量占位。
     */
    Optional<ImageAsset> resolveImageBytes(String prompt, PptThemeDTO theme);

    /**
     * 带目标槽位尺寸（pt）的配图生成方法，用于按槽位纵横比自适应选择生图分辨率。
     */
    default Optional<ImageAsset> resolveImageBytes(
            String prompt, PptThemeDTO theme, double widthPt, double heightPt) {
        return resolveImageBytes(prompt, theme);
    }

    /**
     * 带完整演示文稿/单页上下文与槽位尺寸的配图生成方法。
     */
    default Optional<ImageAsset> resolveImageBytes(
            ImagePromptContext ctx, PptThemeDTO theme, double widthPt, double heightPt) {
        String raw = ctx != null ? ctx.imagePrompt() : null;
        return resolveImageBytes(raw, theme, widthPt, heightPt);
    }
}
