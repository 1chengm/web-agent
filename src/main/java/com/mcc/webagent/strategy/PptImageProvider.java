package com.mcc.webagent.strategy;

import com.mcc.webagent.model.dto.PptThemeDTO;

import java.util.Optional;

/**
 * PPT 配图解析策略接口（对应 DAG 的 {@code IMAGES} 阶段）：
 * V1 由 {@link VectorPlaceholderImageProvider} 零耗时直通（由渲染器绘制主题色原生矢量占位卡片），
 * V2 可无缝替换为百炼文生图 / Unsplash 策略及异步失败补偿重试。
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
     * 根据画面描述与主题解析配图字节；返回 {@link Optional#empty()} 时表示走主题色原生矢量占位。
     *
     * @param prompt 配图提示词
     * @param theme  当前 PPT 主题
     * @return 图片资源（可为空）
     */
    Optional<ImageAsset> resolveImageBytes(String prompt, PptThemeDTO theme);

    /**
     * 带目标槽位尺寸（pt）的配图生成方法，用于按槽位纵横比自适应选择生图分辨率。
     *
     * @param prompt   配图提示词
     * @param theme    当前 PPT 主题
     * @param widthPt  目标区块宽度（pt）
     * @param heightPt 目标区块高度（pt）
     * @return 图片资源（可为空）
     */
    default Optional<ImageAsset> resolveImageBytes(
            String prompt, PptThemeDTO theme, double widthPt, double heightPt) {
        return resolveImageBytes(prompt, theme);
    }
}
