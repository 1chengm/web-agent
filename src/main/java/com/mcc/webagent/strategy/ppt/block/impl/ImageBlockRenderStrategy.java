package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.openxmlformats.schemas.drawingml.x2006.main.CTBlipFillProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTRelativeRect;
import org.openxmlformats.schemas.presentationml.x2006.main.CTPicture;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Locale;
import java.util.Set;

/**
 * 配图块渲染策略（{@code type = "image"}，纯离线渲染器，零网络/模型依赖）：
 * 从预解析配图缓存中读取位图并执行等比居中裁剪嵌入；无图时绘制主题色圆角矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class ImageBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("image");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptLayoutUtils.RectPt rect = ctx.rect();
        PptThemeDTO theme = ctx.theme();

        String cacheKey = ctx.slideDto().getPageIndex() + ":" + block.getId();
        PptImageStrategy.ImageAsset asset = ctx.imageCache() != null ? ctx.imageCache().get(cacheKey) : null;

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));

        if (asset != null && asset.bytes() != null && asset.bytes().length > 0) {
            PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));
            double pad = 6.0;
            double imgX = rect.x() + pad;
            double imgY = rect.y() + pad;
            double imgW = Math.max(20.0, rect.width() - pad * 2.0);
            double imgH = Math.max(20.0, rect.height() - pad * 2.0);

            PictureData.PictureType picType = detectPictureType(asset.bytes(), asset.contentType());
            XSLFPictureData pd = ctx.ppt().addPicture(asset.bytes(), picType);
            XSLFPictureShape pic = ctx.slide().createPicture(pd);
            pic.setAnchor(new Rectangle2D.Double(imgX, imgY, imgW, imgH));
            applyCenterCrop(pic, asset.bytes(), imgW, imgH);
            return;
        }

        Color accentSoft = PoiRenderHelper.parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color accent = PoiRenderHelper.parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkSoft = PoiRenderHelper.parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, accentSoft, accent, PoiRenderHelper.resolveRadiusPt(theme));
        XSLFTextBox box = PoiRenderHelper.createInnerTextBox(ctx.slide(), rect, 16.0);
        box.setVerticalAlignment(VerticalAlignment.MIDDLE);

        String label = (block.getImageCaption() != null && !block.getImageCaption().isBlank())
                ? block.getImageCaption().trim()
                : ((block.getImagePrompt() != null && !block.getImagePrompt().isBlank())
                        ? block.getImagePrompt().trim()
                        : "视觉配图区域");

        XSLFTextParagraph p1 = PoiRenderHelper.addStyledParagraph(box, "配图示意", theme, false, 12.0, true, accent, 6.0, 120.0);
        p1.setTextAlign(TextParagraph.TextAlign.CENTER);
        XSLFTextParagraph p2 = PoiRenderHelper.addStyledParagraph(box, label, theme, false, 13.0, false, inkSoft, 0.0, 135.0);
        p2.setTextAlign(TextParagraph.TextAlign.CENTER);
        PoiRenderHelper.applySafeAutofit(box);
    }

    private static void applyCenterCrop(XSLFPictureShape pic, byte[] imageBytes, double slotW, double slotH) {
        if (slotW <= 0 || slotH <= 0) {
            return;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
                return;
            }
            if (!(pic.getXmlObject() instanceof CTPicture ctPic) || ctPic.getBlipFill() == null) {
                return;
            }
            CTBlipFillProperties fill = ctPic.getBlipFill();
            double slotRatio = slotW / slotH;
            double imgRatio = img.getWidth() / (double) img.getHeight();
            if (Math.abs(imgRatio - slotRatio) < 0.02) {
                return;
            }
            CTRelativeRect src = fill.isSetSrcRect() ? fill.getSrcRect() : fill.addNewSrcRect();
            if (imgRatio > slotRatio) {
                int crop = (int) Math.round((1.0 - slotRatio / imgRatio) / 2.0 * 100_000.0);
                src.setL(crop);
                src.setR(crop);
            } else {
                int crop = (int) Math.round((1.0 - imgRatio / slotRatio) / 2.0 * 100_000.0);
                src.setT(crop);
                src.setB(crop);
            }
        } catch (Exception ignored) {
            // 读取图片尺寸失败时保持默认填充，不中断渲染
        }
    }

    private static PictureData.PictureType detectPictureType(byte[] bytes, String contentType) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return PictureData.PictureType.JPEG;
        }
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("jpeg")) {
            return PictureData.PictureType.JPEG;
        }
        return PictureData.PictureType.PNG;
    }
}
