package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.service.PptService;
import com.mcc.webagent.service.SiteCodeService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.VisualSelectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;

class VisualSelectionServiceImplTest {

    private SiteCodeService siteCodeService;
    private SiteService siteService;
    private PptService pptService;
    private VisualSelectionService manager;

    @BeforeEach
    void setUp() {
        siteCodeService = Mockito.mock(SiteCodeService.class);
        siteService = Mockito.mock(SiteService.class);
        pptService = Mockito.mock(PptService.class);
        manager = new VisualSelectionServiceImpl(siteCodeService, siteService, pptService, new ObjectMapper());
    }

    @Test
    void buildsDualLayerWebSourceWindowsAndMarksTargetLines() {
        String cardSource = """
                <template>
                  <div class="card">
                    <h3>{{ title }}</h3>
                    <button class="cta">立即购买</button>
                  </div>
                </template>
                """;
        String homeSource = """
                <template>
                  <section>
                    <PricingCard title="专业版" price="99" />
                  </section>
                </template>
                """;
        when(siteCodeService.readFile(argThat((SiteFileQueryParam p) ->
                p != null && "src/components/PricingCard.vue".equals(p.getPath()))))
                .thenReturn(new SiteFileContentVO("src/components/PricingCard.vue", cardSource));
        when(siteCodeService.readFile(argThat((SiteFileQueryParam p) ->
                p != null && "src/views/HomeView.vue".equals(p.getPath()))))
                .thenReturn(new SiteFileContentVO("src/views/HomeView.vue", homeSource));

        VisualSelectionDTO sel = new VisualSelectionDTO();
        sel.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        sel.setSiteId(15L);
        sel.setVersion(3);
        sel.setFilePath("src/components/PricingCard.vue");
        sel.setLine(4);
        sel.setColumn(5);
        sel.setOwnerFilePath("src/views/HomeView.vue");
        sel.setOwnerLine(3);
        sel.setOwnerColumn(5);
        sel.setTagName("button");
        sel.setSelector("button.cta");
        sel.setTextSnippet("立即购买");
        sel.setComputedStyles(Map.of("backgroundColor", "rgb(37, 99, 235)", "fontSize", "14px"));

        String context = manager.buildWebElementsContext(1L, 15L, List.of(sel));

        assertThat(context)
                .contains("<selected_elements>")
                .contains("</selected_elements>")
                .contains("source=src/components/PricingCard.vue:4:5")
                .contains("owner_callsite=src/views/HomeView.vue:3:5")
                .contains(">>>    4 |     <button class=\"cta\">立即购买</button>")
                .contains(">>>    3 |     <PricingCard title=\"专业版\" price=\"99\" />")
                .contains("backgroundColor: rgb(37, 99, 235)");
    }

    @Test
    void silentlyDegradesOnPathTraversalOrMissingFileAndDropsCrossSiteSelection() {
        when(siteCodeService.readFile(argThat((SiteFileQueryParam p) ->
                p != null && "src/Missing.vue".equals(p.getPath()))))
                .thenThrow(BusinessException.notFound("文件不存在"));

        VisualSelectionDTO traversal = new VisualSelectionDTO();
        traversal.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        traversal.setSiteId(15L);
        traversal.setVersion(2);
        traversal.setFilePath("../../etc/passwd");
        traversal.setLine(1);
        traversal.setTagName("div");
        traversal.setSelector("main > div.hero");
        traversal.setTextSnippet("安全降级文本");
        traversal.setHtmlSnippet("<div class=\"hero\">安全降级文本</div>");

        VisualSelectionDTO missing = new VisualSelectionDTO();
        missing.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        missing.setSiteId(15L);
        missing.setVersion(2);
        missing.setFilePath("src/Missing.vue");
        missing.setLine(10);
        missing.setSelector("footer > p");
        missing.setHtmlSnippet("<p>版权所有</p>");

        VisualSelectionDTO crossSite = new VisualSelectionDTO();
        crossSite.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        crossSite.setSiteId(999L);
        crossSite.setVersion(1);
        crossSite.setFilePath("src/App.vue");
        crossSite.setTextSnippet("其他站点内容");

        String ctx = manager.buildWebElementsContext(1L, 15L, List.of(traversal, missing, crossSite));
        assertThat(ctx)
                .contains("main > div.hero")
                .contains("安全降级文本")
                .contains("<div class=\"hero\">安全降级文本</div>")
                .contains("footer > p")
                .doesNotContain("/etc/passwd")
                .doesNotContain("其他站点内容");
    }

    @Test
    void buildsPptBlocksContextWithEnrichedSlideTitleAndBlockJson() {
        PptBlockDTO kpiBlock = new PptBlockDTO();
        kpiBlock.setId("kpi_1");
        kpiBlock.setType("kpi");
        kpiBlock.setKpiValue("42%");
        kpiBlock.setKpiLabel("年度增长率");

        PptSlideDTO slide2 = new PptSlideDTO();
        slide2.setPageIndex(2);
        slide2.setTitle("核心增长指标");
        slide2.setBlocks(List.of(kpiBlock));

        PptDeckVO deck = new PptDeckVO();
        deck.setId(77L);
        deck.setSlides(List.of(slide2));
        when(pptService.getDeckByConversation(1L, 42L)).thenReturn(deck);

        VisualSelectionDTO sel = new VisualSelectionDTO();
        sel.setKind(VisualSelectionDTO.KIND_PPT_BLOCK);
        sel.setDeckId(77L);
        sel.setPageIndex(2);
        sel.setBlockId("kpi_1");
        sel.setBlockType("kpi");
        sel.setTextSnippet("42% 年度增长率");

        String ctx = manager.buildPptBlocksContext(1L, 42L, List.of(sel));
        assertThat(ctx)
                .contains("<selected_ppt_blocks>")
                .contains("pageIndex=2 blockId=kpi_1 blockType=kpi")
                .contains("slideTitle: \"核心增长指标\"")
                .contains("currentBlockJson:")
                .contains("\"kpiValue\":\"42%\"")
                .contains("</selected_ppt_blocks>");
    }

    @Test
    void clampsMaxFiveItemsAndRoundTripsCompactMessageBlocksForEditLastTurn() {
        List<VisualSelectionDTO> seven = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            VisualSelectionDTO s = new VisualSelectionDTO();
            s.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
            s.setSiteId(15L);
            s.setVersion(4);
            s.setFilePath("src/views/HomeView.vue");
            s.setLine(10 + i);
            s.setColumn(3);
            s.setOwnerFilePath("src/App.vue");
            s.setOwnerLine(2);
            s.setTagName("button");
            s.setSelector("button#b" + i);
            s.setTextSnippet("按钮 " + i);
            s.setHtmlSnippet("<button>冗长 HTML</button>");
            s.setComputedStyles(Map.of("color", "red"));
            seven.add(s);
        }

        Map<String, Object> block = manager.toMessageBlock(seven);
        assertThat(block).isNotNull();
        assertThat(block.get("type")).isEqualTo(MessageBlockTypeEnum.SELECTION.getCode());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) block.get("items");
        assertThat(items).hasSize(5);
        assertThat(items.get(0)).doesNotContainKeys("htmlSnippet", "computedStyles");

        List<VisualSelectionDTO> restored = manager.fromMessageBlocks(List.of(
                block,
                Map.of("type", "text", "text", "把这些按钮改成圆角")));
        assertThat(restored).hasSize(5);
        assertThat(restored.get(0).getFilePath()).isEqualTo("src/views/HomeView.vue");
        assertThat(restored.get(0).getLine()).isEqualTo(11);
        assertThat(restored.get(0).getOwnerFilePath()).isEqualTo("src/App.vue");
        assertThat(restored.get(4).getSelector()).isEqualTo("button#b5");
    }
}
