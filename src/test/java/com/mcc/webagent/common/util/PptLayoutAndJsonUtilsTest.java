package com.mcc.webagent.common.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.common.util.PptThemeCatalog;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PptLayoutAndJsonUtilsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void solvesTwoColumnRowInsideSafeAreaWithoutAwt() {
        PptFlexNodeDTO left = new PptFlexNodeDTO();
        left.setType("block");
        left.setBlockId("left_b");
        PptFlexNodeDTO right = new PptFlexNodeDTO();
        right.setType("block");
        right.setBlockId("right_b");

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("row");
        root.setGapPt(20.0);
        root.setRatios(List.of(1.0, 1.0));
        root.setChildren(List.of(left, right));

        Map<String, PptLayoutUtils.RectPt> rects = PptLayoutUtils.solve(root);
        PptLayoutUtils.RectPt r1 = rects.get("left_b");
        PptLayoutUtils.RectPt r2 = rects.get("right_b");
        assertThat(r1.x() + r1.width() + 20.0).isCloseTo(r2.x(), org.assertj.core.data.Offset.offset(0.5));
        assertThat(r2.x() + r2.width()).isLessThanOrEqualTo(960.0);
        assertThat(r1.y() + r1.height()).isLessThanOrEqualTo(540.0);
    }

    @Test
    void normalizerStripsMarkdownFencesDowngradesUnknownBlockAndBuildsFallbackSlide() {
        String messy = """
                好的，这是生成的页面 JSON：
                ```json
                {
                  "pageIndex": 2,
                  "title": "容错测试",
                  "layoutTree": {"type": "block", "blockId": "b1"},
                  "blocks": [{"id": "b1", "type": "unknown_widget", "text": "正文内容"}]
                }
                ```
                希望满足要求！
                """;
        PptSlideDTO slide = PptJsonUtils.parseAndNormalizeSlide(messy, 2);
        assertThat(slide.getTitle()).isEqualTo("容错测试");
        assertThat(slide.getBlocks().get(0).getType()).isEqualTo("text");

        PptSlideDTO fallback = PptJsonUtils.buildFallbackSlide(3, "降级页标题", List.of("要点一", "要点二"));
        assertThat(fallback.getStatus()).isEqualTo(PptSlideStatusEnum.FALLBACK.getCode());
        assertThat(fallback.getBlocks()).isNotEmpty();
        assertThat(PptLayoutUtils.checkOverflow(fallback)).isEmpty();
    }

    @Test
    void detectsOverflowForDenseBulletBlockAndLoadsAllFourThemes() {
        PptBlockDTO dense = new PptBlockDTO();
        dense.setId("dense_b");
        dense.setType("bullets");
        dense.setItems(List.of(
                "这是一条非常冗长的业务分析要点用于测试确定性折行宽度估算机制是否能够准确发现内容过多导致的容器纵向溢出问题",
                "第二条同样非常冗长的技术架构细节描述说明系统在高并发场景下采用虚拟线程与信号量控制资源消耗",
                "第三条关于前端同源渲染以及原生图表绘制与讲者备注同步导出的完整工程实践总结",
                "第四条关于对象存储归档版本管理以及会话分叉流式复制的详细约束说明",
                "第五条关于单页容错降级策略与中断断点续做机制的可靠性设计说明",
                "第六条继续增加内容密度以确保超出单页高度安全阈值",
                "第七条继续增加内容密度以确保超出单页高度安全阈值",
                "第八条继续增加内容密度以确保超出单页高度安全阈值",
                "第九条继续增加内容密度以确保超出单页高度安全阈值",
                "第十条继续增加内容密度以确保超出单页高度安全阈值",
                "第十一条继续增加内容密度以确保超出单页高度安全阈值",
                "第十二条继续增加内容密度以确保超出单页高度安全阈值",
                "第十三条继续增加内容密度以确保超出单页高度安全阈值",
                "第十四条继续增加内容密度以确保超出单页高度安全阈值",
                "第十五条继续增加内容密度以确保超出单页高度安全阈值",
                "第十六条继续增加内容密度以确保超出单页高度安全阈值",
                "第十七条继续增加内容密度以确保超出单页高度安全阈值",
                "第十八条继续增加内容密度以确保超出单页高度安全阈值"));
        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("block");
        root.setBlockId("dense_b");
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(1);
        slide.setTitle("高密度测试");
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(dense));

        assertThat(PptLayoutUtils.checkOverflow(slide)).isNotEmpty();

        // 模拟 Spring Boot Fat JAR 下 Reactor boundedElastic 线程 TCCL 看不到 BOOT-INF/classes 的场景
        ClassLoader originalTccl = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(ClassLoader.getPlatformClassLoader());
            assertThat(PptThemeCatalog.listThemes()).hasSize(4);
            assertThat(PptThemeCatalog.listPresets()).hasSize(12);
            assertThat(PptThemeCatalog.getThemeOrDefault("unknown").getId()).isEqualTo("editorial");
        } finally {
            Thread.currentThread().setContextClassLoader(originalTccl);
        }
    }
}
