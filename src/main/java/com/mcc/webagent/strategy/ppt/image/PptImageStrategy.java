package com.mcc.webagent.strategy.ppt.image;

import com.mcc.webagent.model.dto.PptThemeDTO;

import java.util.List;
import java.util.Optional;

/**
 * PPT 配图生成策略接口（标准三要素策略：接口 + N 个带 {@code code} 实现 + {@link PptImageStrategyExecutor} 分发器）。
 * 返回 {@link Optional#empty()} 时由渲染层绘制主题色原生矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public interface PptImageStrategy {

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
     * 策略唯一编码（如 {@code qwen} / {@code placeholder}），供分发器启动期注册与 O(1) 路由。
     */
    String getCode();

    /**
     * 判断当前策略是否支持指定编码（忽略大小写与首尾空白）。
     */
    default boolean supports(String code) {
        return code != null && getCode().equalsIgnoreCase(code.trim());
    }

    /**
     * 根据页面上下文、视觉主题与目标槽位尺寸（pt）生成配图字节；返回 {@link Optional#empty()} 表示降级为矢量占位卡片。
     */
    Optional<ImageAsset> generate(
            ImagePromptContext ctx,
            PptThemeDTO theme,
            double widthPt,
            double heightPt);
}
