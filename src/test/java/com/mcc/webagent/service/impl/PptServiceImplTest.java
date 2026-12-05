package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.DocumentIngestManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptCatalogManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.request.SwitchPptThemeRequest;
import com.mcc.webagent.model.request.UpdatePptOutlineRequest;
import com.mcc.webagent.model.request.UpdatePptSlideRequest;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.processor.ppt.PptAgentSlideRewriteProcessor;
import com.mcc.webagent.processor.ppt.PptCanvasSlideUpdateProcessor;
import com.mcc.webagent.processor.ppt.PptImageResolveProcessor;
import com.mcc.webagent.processor.ppt.PptLlmClient;
import com.mcc.webagent.processor.ppt.PptOutlineGenerateProcessor;
import com.mcc.webagent.processor.ppt.PptPipelineProcessor;
import com.mcc.webagent.processor.ppt.PptPipelineProcessorHelper;
import com.mcc.webagent.processor.ppt.PptRenderExportProcessor;
import com.mcc.webagent.processor.ppt.PptSlidesGenerateProcessor;
import com.mcc.webagent.processor.ppt.PptThemeSwitchProcessor;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderExecutor;
import com.mcc.webagent.strategy.ppt.block.impl.BulletsBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.CalloutBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.ChartBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.ImageBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.KpiBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TableBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TextBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TimelineBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.export.PoiPptxExportStrategy;
import com.mcc.webagent.strategy.ppt.export.PptxExportStrategy;
import com.mcc.webagent.strategy.ppt.image.PlaceholderImageStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategyExecutor;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PptServiceImplTest {

    private record CapturedFrame(int seq, SseEventTypeEnum type, Map<String, Object> data) {
    }

    private PptDeckMapper pptDeckMapper;
    private ArtifactMapper artifactMapper;
    private DocumentIngestManager documentIngestManager;
    private TurnPersistenceManager turnPersistenceManager;
    private ModelFactory modelFactory;
    private Model mockModel;
    private ObjectStorageManager storageManager;
    private ObjectProvider<ObjectStorageManager> storageProvider;
    private PptCatalogManager catalogManager;
    private PptDeckManager pptDeckManager;
    private WebAgentProperties props;
    private ObjectMapper objectMapper;
    private PptImageStrategyExecutor imageStrategyExecutor;
    private PptServiceImpl service;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, PptDeckPO.class);
        TableInfoHelper.initTableInfo(assistant, ArtifactPO.class);
    }

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        props = new WebAgentProperties();
        props.getPpt().setSlideConcurrency(2);
        props.getPpt().setMaxSlideRepairAttempts(1);

        pptDeckMapper = Mockito.mock(PptDeckMapper.class);
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        documentIngestManager = Mockito.mock(DocumentIngestManager.class);
        turnPersistenceManager = Mockito.mock(TurnPersistenceManager.class);
        modelFactory = Mockito.mock(ModelFactory.class);
        mockModel = Mockito.mock(Model.class);
        storageManager = Mockito.mock(ObjectStorageManager.class);
        storageProvider = Mockito.mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storageManager);

        props.getPpt().getImage().setProvider(PlaceholderImageStrategy.CODE);
        catalogManager = new PptCatalogManager(objectMapper, props);
        catalogManager.init();
        pptDeckManager = new PptDeckManager(pptDeckMapper, artifactMapper);
        imageStrategyExecutor = new PptImageStrategyExecutor(List.of(new PlaceholderImageStrategy()), props);

        when(modelFactory.hasSlot(ModelSlotEnum.PPT)).thenReturn(true);
        when(modelFactory.getModel(ModelSlotEnum.PPT)).thenReturn(mockModel);

        service = assembleService(imageStrategyExecutor);
    }

    private PptServiceImpl assembleService(PptImageStrategyExecutor customImageExecutor) {
        PptBlockRenderExecutor blockRenderExecutor = new PptBlockRenderExecutor(List.of(
                new TextBlockRenderStrategy(),
                new BulletsBlockRenderStrategy(),
                new CalloutBlockRenderStrategy(),
                new KpiBlockRenderStrategy(),
                new TimelineBlockRenderStrategy(),
                new TableBlockRenderStrategy(),
                new ChartBlockRenderStrategy(),
                new ImageBlockRenderStrategy()));
        PptxExportStrategy exportStrategy = new PoiPptxExportStrategy(blockRenderExecutor);
        PptLlmClient llmClient = new PptLlmClient(modelFactory, props, objectMapper);
        List<PptPipelineProcessor> processors = List.of(
                new PptOutlineGenerateProcessor(
                        documentIngestManager, catalogManager, pptDeckManager, llmClient, props, objectMapper),
                new PptSlidesGenerateProcessor(pptDeckManager, llmClient, props),
                new PptAgentSlideRewriteProcessor(llmClient),
                new PptCanvasSlideUpdateProcessor(pptDeckManager),
                new PptThemeSwitchProcessor(pptDeckManager),
                new PptImageResolveProcessor(pptDeckManager, customImageExecutor, storageProvider, props),
                new PptRenderExportProcessor(pptDeckManager, exportStrategy, storageProvider, props));
        PptPipelineProcessorHelper helper = new PptPipelineProcessorHelper(processors, pptDeckManager);
        return new PptServiceImpl(pptDeckManager, catalogManager, turnPersistenceManager, helper, props);
    }

    @Test
    void generateOutlineIngestsAttachmentsCachesSourceSummaryAndUpsertsSameDeckOnReRun() {
        List<PptSourceSectionDTO> sections = List.of(
                new PptSourceSectionDTO(50L, "spec.md", "S1:1", "背景", "核心需求摘要"));
        when(documentIngestManager.ingestAttachments(1L, 10L, List.of(50L))).thenReturn(sections);
        when(mockModel.stream(anyList(), anyList(), any())).thenReturn(Flux.just(
                chatResp("""
                        {"title":"云原生架构汇报","slides":[
                          {"pageIndex":1,"title":"封面","keyPoints":["背景介绍"]},
                          {"pageIndex":2,"title":"核心设计","keyPoints":["微服务","可观测"]}
                        ]}""", 120, 60)));

        // 首次创建
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        doAnswer(inv -> {
            ArtifactPO a = inv.getArgument(0);
            a.setId(900L);
            return 1;
        }).when(artifactMapper).insert(any(ArtifactPO.class));
        doAnswer(inv -> {
            PptDeckPO d = inv.getArgument(0);
            d.setId(100L);
            return 1;
        }).when(pptDeckMapper).insert(any(PptDeckPO.class));

        List<CapturedFrame> frames = new ArrayList<>();
        AgentEventMapper eventMapper = newEventMapper(frames);

        PptDeckVO first = service.generateOutline(
                1L, 10L, 1L, "云原生架构", 2, "editorial", List.of(50L), eventMapper, new AtomicBoolean(false));

        assertThat(first.getId()).isEqualTo(100L);
        assertThat(first.getArtifactId()).isEqualTo(900L);
        assertThat(first.getStatus()).isEqualTo(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertThat(first.getStage()).isEqualTo(PptStageEnum.OUTLINE.getCode());
        assertThat(first.getRevision()).isEqualTo(1);
        assertThat(eventMapper.usageAccumulator().totalPromptTokens()).isEqualTo(120);
        assertThat(frames).anySatisfy(f -> assertThat(asMeta(f)).containsEntry("stage", "outline"));

        // 再次调用同会话 generateOutline 应执行 Upsert，复用同一 artifactId，不再次 insert artifact
        PptDeckPO existing = new PptDeckPO();
        existing.setId(100L);
        existing.setUserId(1L);
        existing.setConversationId(10L);
        existing.setArtifactId(900L);
        existing.setRevision(1);
        existing.setSourceSummary(sections);
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        PptDeckVO second = service.generateOutline(
                1L, 10L, 2L, "云原生架构升级版", 2, "corporate", null, eventMapper, new AtomicBoolean(false));

        assertThat(second.getRevision()).isEqualTo(2);
        assertThat(second.getArtifactId()).isEqualTo(900L);
        verify(artifactMapper, times(1)).insert(any(ArtifactPO.class));
        verify(pptDeckMapper, times(1)).insert(any(PptDeckPO.class));
    }

    @Test
    void generateOutlineRejectsCrossUserBeforeDocumentIngestOrLlmCall() {
        PptDeckPO othersDeck = sampleOutlineDeck(105L, 99L, 15L, 905L, 2);
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(othersDeck);

        assertThatThrownBy(() -> service.generateOutline(
                1L, 15L, 1L, "跨用户越权主题", 4, "editorial", List.of(50L), null, new AtomicBoolean(false)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        verify(documentIngestManager, never()).ingestAttachments(any(), any(), any());
        verify(mockModel, never()).stream(anyList(), anyList(), any());
    }

    @Test
    void generateDeckReadsCachedSourcesEmitsIncrementalFramesDowngradesPersistentOverflowAndUpdatesSingleArtifact() {
        PptDeckPO deck = sampleOutlineDeck(100L, 1L, 10L, 900L, 2);
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(deck);

        String goodSlide1 = """
                {"pageIndex":1,"title":"封面","speakerNotes":"开场介绍",
                 "layoutTree":{"type":"block","blockId":"b1"},
                 "blocks":[{"id":"b1","type":"bullets","title":"要点","items":["要点一","要点二"]}]}""";
        String badJson = "not-valid-json-at-all";

        when(mockModel.stream(anyList(), anyList(), any())).thenAnswer(inv -> {
            List<io.agentscope.core.message.Msg> msgs = inv.getArgument(0);
            String userText = msgs.get(1).getTextContent();
            if (userText.contains("第 1 页")) {
                return Flux.just(chatResp(goodSlide1, 80, 40));
            }
            return Flux.just(chatResp(badJson, 50, 20));
        });

        List<CapturedFrame> frames = new ArrayList<>();
        AgentEventMapper eventMapper = newEventMapper(frames);

        PptDeckVO result = service.generateDeck(1L, 10L, 2L, "请精简表达", eventMapper, new AtomicBoolean(false));

        verify(documentIngestManager, never()).ingestAttachments(any(), any(), any());
        assertThat(result.getStatus()).isEqualTo(PptDeckStatusEnum.READY.getCode());
        assertThat(result.getStage()).isEqualTo(PptStageEnum.RENDER.getCode());
        assertThat(result.getSlides()).hasSize(2);
        assertThat(result.getSlides().get(0).getStatus()).isEqualTo(PptSlideStatusEnum.READY.getCode());
        assertThat(result.getSlides().get(1).getStatus()).isEqualTo(PptSlideStatusEnum.FALLBACK.getCode());
        assertThat(result.getDownloadUrl()).isEqualTo("/api/artifacts/900/download");

        verify(storageManager).putBytes(eq("web-agent"), eq("ppt/1/100/v2.pptx"), any(byte[].class), contains("presentationml"));
        verify(artifactMapper, never()).insert(any(ArtifactPO.class));
        verify(artifactMapper).updateById(any(ArtifactPO.class));

        long slideReadyFrames = frames.stream()
                .filter(f -> "slide_ready".equals(asMeta(f).get("stage")))
                .count();
        assertThat(slideReadyFrames).isEqualTo(2);
        CapturedFrame terminal = frames.get(frames.size() - 1);
        assertThat(asMeta(terminal))
                .containsEntry("stage", "ready")
                .doesNotContainKey("slides");
    }

    @Test
    void generateDeckPausesOnStopRequestedAndResumesSkippingAlreadyReadySlides() {
        PptDeckPO deck = sampleOutlineDeck(101L, 1L, 11L, 901L, 2);
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(deck);

        AtomicBoolean stopped = new AtomicBoolean(true);
        PptDeckVO paused = service.generateDeck(1L, 11L, 3L, null, newEventMapper(new ArrayList<>()), stopped);
        assertThat(paused.getStatus()).isEqualTo(PptDeckStatusEnum.PAUSED.getCode());
        assertThat(paused.getStage()).isEqualTo(PptStageEnum.SLIDES.getCode());
        verify(storageManager, never()).putBytes(any(), any(), any(), any());

        PptSlideDTO ready1 = sampleReadySlide(1, "已完成第一页");
        PptSlideDTO pending2 = new PptSlideDTO();
        pending2.setPageIndex(2);
        pending2.setTitle("待续做第二页");
        pending2.setStatus(PptSlideStatusEnum.PENDING.getCode());
        deck.setSlidesJson(List.of(ready1, pending2));

        String slide2Json = """
                {"pageIndex":2,"title":"续做完成页","layoutTree":{"type":"block","blockId":"b2"},
                 "blocks":[{"id":"b2","type":"text","text":"第二页正文"}]}""";
        when(mockModel.stream(anyList(), anyList(), any())).thenReturn(Flux.just(chatResp(slide2Json, 60, 30)));

        PptDeckVO resumed = service.generateDeck(1L, 11L, 4L, null, newEventMapper(new ArrayList<>()), new AtomicBoolean(false));
        assertThat(resumed.getStatus()).isEqualTo(PptDeckStatusEnum.READY.getCode());
        assertThat(resumed.getSlides().get(0).getTitle()).isEqualTo("已完成第一页");
        assertThat(resumed.getSlides().get(1).getTitle()).isEqualTo("续做完成页");
        verify(mockModel, times(1)).stream(anyList(), anyList(), any());
    }

    @Test
    void generateDeckPausesDuringImagesStageAndResumesSkippingReadyAndFallbackSlidesWithZeroLlmCalls() {
        PptDeckPO deck = sampleOutlineDeck(102L, 1L, 12L, 902L, 2);
        PptSlideDTO readyImageSlide = sampleReadyImageSlide(1, "封面配图页", "img1");
        PptSlideDTO fallbackSlide = sampleReadySlide(2, "降级安全页");
        fallbackSlide.setStatus(PptSlideStatusEnum.FALLBACK.getCode());
        deck.setSlidesJson(List.of(readyImageSlide, fallbackSlide));
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(deck);

        AtomicBoolean stopRequested = new AtomicBoolean(false);
        PptImageStrategy stoppingImageStrategy = Mockito.mock(PptImageStrategy.class);
        when(stoppingImageStrategy.getCode()).thenReturn(PlaceholderImageStrategy.CODE);
        when(stoppingImageStrategy.generate(
                any(PptImageStrategy.ImagePromptContext.class), any(), anyDouble(), anyDouble()))
                .thenAnswer(inv -> {
                    stopRequested.set(true);
                    return Optional.empty();
                });

        PptServiceImpl customService = assembleService(
                new PptImageStrategyExecutor(List.of(stoppingImageStrategy), props));
        List<CapturedFrame> frames = new ArrayList<>();
        PptDeckVO paused = customService.generateDeck(1L, 12L, 5L, null, newEventMapper(frames), stopRequested);

        // Images 阶段暂停：落 PAUSED + stage=IMAGES + 发 paused 帧 + 不进入 Render 上传 pptx
        assertThat(paused.getStatus()).isEqualTo(PptDeckStatusEnum.PAUSED.getCode());
        assertThat(paused.getStage()).isEqualTo(PptStageEnum.IMAGES.getCode());
        assertThat(frames).anySatisfy(f -> assertThat(asMeta(f)).containsEntry("stage", "paused"));
        verify(storageManager, never()).putBytes(any(), contains(".pptx"), any(), any());
        // READY 与 FALLBACK 页均被跳过 -> 零 LLM 调用
        verify(mockModel, never()).stream(anyList(), anyList(), any());

        // 续做：再次调用 generateDeck（stopRequested=false），依然零 LLM 调用并顺利完成渲染
        PptServiceImpl resumeService = assembleService(
                new PptImageStrategyExecutor(List.of(new PlaceholderImageStrategy()), props));
        PptDeckVO resumed = resumeService.generateDeck(1L, 12L, 6L, null, newEventMapper(new ArrayList<>()), new AtomicBoolean(false));
        assertThat(resumed.getStatus()).isEqualTo(PptDeckStatusEnum.READY.getCode());
        assertThat(resumed.getStage()).isEqualTo(PptStageEnum.RENDER.getCode());
        verify(mockModel, never()).stream(anyList(), anyList(), any());
        verify(storageManager, times(1)).putBytes(eq("web-agent"), eq("ppt/1/102/v2.pptx"), any(byte[].class), any());
    }

    @Test
    void editAndThemeSwitchFailuresNeverPolluteReadyDeckOrArtifact() {
        PptDeckPO readyDeck = sampleOutlineDeck(301L, 1L, 31L, 931L, 1);
        readyDeck.setStatus(PptDeckStatusEnum.READY.getCode());
        readyDeck.setStage(PptStageEnum.RENDER.getCode());
        readyDeck.setThemeId("editorial");
        readyDeck.setRevision(3);
        readyDeck.setSlidesJson(List.of(sampleReadySlide(1, "稳态首页")));

        when(pptDeckMapper.selectById(301L)).thenReturn(readyDeck);
        when(turnPersistenceManager.hasActiveTurn(31L)).thenReturn(false);
        doThrow(new RuntimeException("MinIO 临时不可用"))
                .when(storageManager).putBytes(any(), contains(".pptx"), any(), any());

        SwitchPptThemeRequest req = new SwitchPptThemeRequest();
        req.setRevision(3);
        req.setThemeId("dark");

        assertThatThrownBy(() -> service.switchThemeByCanvas(1L, 301L, req))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MinIO 临时不可用");

        // 零 DB 污染：既未写中间 stage，也未标 FAILED，Artifact 与 Deck 原封不动
        verify(pptDeckMapper, never()).update(any(), any());
        verify(pptDeckMapper, never()).updateById(any(PptDeckPO.class));
        verify(artifactMapper, never()).update(any(), any());
        verify(artifactMapper, never()).updateById(any(ArtifactPO.class));
        assertThat(readyDeck.getStatus()).isEqualTo(PptDeckStatusEnum.READY.getCode());
        assertThat(readyDeck.getStage()).isEqualTo(PptStageEnum.RENDER.getCode());
        assertThat(readyDeck.getThemeId()).isEqualTo("editorial");
        assertThat(readyDeck.getRevision()).isEqualTo(3);
    }

    @Test
    void canvasEditsReturnResourceConflictWhenDeckLockIsHeldByConcurrentEdit() throws Exception {
        PptDeckPO readyDeck = sampleOutlineDeck(401L, 1L, 41L, 941L, 1);
        readyDeck.setStatus(PptDeckStatusEnum.READY.getCode());
        readyDeck.setSlidesJson(List.of(sampleReadySlide(1, "并发测试页")));
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(readyDeck);
        when(pptDeckMapper.selectById(401L)).thenReturn(readyDeck);
        when(turnPersistenceManager.hasActiveTurn(41L)).thenReturn(false);

        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch releaseAgentEdit = new CountDownLatch(1);

        doAnswer(inv -> {
            lockAcquired.countDown();
            releaseAgentEdit.await(5, TimeUnit.SECONDS);
            return null;
        }).when(storageManager).putBytes(eq("web-agent"), contains("v2.pptx"), any(byte[].class), any());

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<PptDeckVO> holder = pool.submit(() ->
                    service.switchThemeByAgent(1L, 41L, "dark", null));

            assertThat(lockAcquired.await(5, TimeUnit.SECONDS)).isTrue();

            UpdatePptOutlineRequest outlineReq = new UpdatePptOutlineRequest();
            outlineReq.setRevision(1);
            outlineReq.setOutline(readyDeck.getOutlineJson());

            assertThatThrownBy(() -> service.updateOutlineByCanvas(1L, 401L, outlineReq))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(ErrorCodeEnum.RESOURCE_CONFLICT);

            SwitchPptThemeRequest themeReq = new SwitchPptThemeRequest();
            themeReq.setRevision(1);
            themeReq.setThemeId("minimal");
            assertThatThrownBy(() -> service.switchThemeByCanvas(1L, 401L, themeReq))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(ErrorCodeEnum.RESOURCE_CONFLICT);

            releaseAgentEdit.countDown();
            PptDeckVO done = holder.get(5, TimeUnit.SECONDS);
            assertThat(done.getThemeId()).isEqualTo("dark");
        }
    }

    @Test
    void canvasDirectEditsSyncRerenderWhenSlidesExistAndEnforceActiveTurnAndOptimisticLock() {
        // 1. 大纲态改主题仅改库不渲染
        PptDeckPO outlineDeck = sampleOutlineDeck(200L, 1L, 20L, 920L, 2);
        when(pptDeckMapper.selectById(200L)).thenReturn(outlineDeck);
        when(turnPersistenceManager.hasActiveTurn(20L)).thenReturn(false);

        SwitchPptThemeRequest themeReq = new SwitchPptThemeRequest();
        themeReq.setRevision(1);
        themeReq.setThemeId("dark");
        PptDeckVO updatedOutlineTheme = service.switchThemeByCanvas(1L, 200L, themeReq);
        assertThat(updatedOutlineTheme.getThemeId()).isEqualTo("dark");
        assertThat(updatedOutlineTheme.getRevision()).isEqualTo(2);
        verify(storageManager, never()).putBytes(any(), any(), any(), any());

        // 2. 已有 slides 时，单页微调与换主题均同步重渲染并原地更新 artifact
        PptDeckPO readyDeck = sampleOutlineDeck(201L, 1L, 21L, 921L, 1);
        readyDeck.setStatus(PptDeckStatusEnum.READY.getCode());
        readyDeck.setSlidesJson(List.of(sampleReadySlide(1, "旧标题")));
        when(pptDeckMapper.selectById(201L)).thenReturn(readyDeck);
        when(turnPersistenceManager.hasActiveTurn(21L)).thenReturn(false);

        UpdatePptSlideRequest slideReq = new UpdatePptSlideRequest();
        slideReq.setRevision(1);
        slideReq.setPageIndex(1);
        slideReq.setSlide(sampleReadySlide(1, "画布手工新标题"));
        PptDeckVO afterSlideEdit = service.updateSlideByCanvas(1L, 201L, slideReq);
        assertThat(afterSlideEdit.getSlides().get(0).getTitle()).isEqualTo("画布手工新标题");
        assertThat(afterSlideEdit.getRevision()).isEqualTo(2);
        verify(storageManager, times(1)).putBytes(eq("web-agent"), eq("ppt/1/201/v2.pptx"), any(byte[].class), any());

        // 3. 活跃轮次或 revision 冲突抛 409
        when(turnPersistenceManager.hasActiveTurn(21L)).thenReturn(true);
        UpdatePptOutlineRequest outlineReq = new UpdatePptOutlineRequest();
        outlineReq.setOutline(readyDeck.getOutlineJson());
        assertThatThrownBy(() -> service.updateOutlineByCanvas(1L, 201L, outlineReq))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);

        when(turnPersistenceManager.hasActiveTurn(21L)).thenReturn(false);
        SwitchPptThemeRequest staleRev = new SwitchPptThemeRequest();
        staleRev.setRevision(1);
        staleRev.setThemeId("minimal");
        assertThatThrownBy(() -> service.switchThemeByCanvas(1L, 201L, staleRev))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.RESOURCE_CONFLICT);

        // 4. Agent 轻量摘要包含最新画布编辑标题与状态
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(readyDeck);
        String summary = service.buildAgentDeckSummary(1L, 21L);
        assertThat(summary)
                .contains("deckId=201")
                .contains("status=READY")
                .contains("画布手工新标题");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMeta(CapturedFrame frame) {
        return (Map<String, Object>) frame.data().get("meta");
    }

    private static ChatResponse chatResp(String text, int inTokens, int outTokens) {
        return ChatResponse.builder()
                .id("resp-1")
                .content(List.of(TextBlock.builder().text(text).build()))
                .usage(new ChatUsage(inTokens, outTokens, 0.5))
                .build();
    }

    private AgentEventMapper newEventMapper(List<CapturedFrame> frames) {
        AtomicInteger seq = new AtomicInteger(0);
        return new AgentEventMapper(1L, (turnId, type, data) -> {
            int s = seq.incrementAndGet();
            frames.add(new CapturedFrame(s, type, data));
            return s;
        }, null);
    }

    private static PptDeckPO sampleOutlineDeck(Long id, Long userId, Long convId, Long artifactId, int pages) {
        PptOutlineDTO outline = new PptOutlineDTO();
        outline.setTitle("测试文稿");
        List<PptOutlineDTO.SlideOutlineItem> items = new ArrayList<>();
        for (int i = 1; i <= pages; i++) {
            PptOutlineDTO.SlideOutlineItem item = new PptOutlineDTO.SlideOutlineItem();
            item.setPageIndex(i);
            item.setTitle("第 " + i + " 页标题");
            item.setKeyPoints(List.of("核心要点 A", "核心要点 B"));
            items.add(item);
        }
        outline.setSlides(items);

        PptDeckPO deck = new PptDeckPO();
        deck.setId(id);
        deck.setUserId(userId);
        deck.setConversationId(convId);
        deck.setArtifactId(artifactId);
        deck.setTitle("测试文稿");
        deck.setThemeId("editorial");
        deck.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        deck.setStage(PptStageEnum.OUTLINE.getCode());
        deck.setOutlineJson(outline);
        deck.setSlidesJson(new ArrayList<>());
        deck.setSourceSummary(List.of(new PptSourceSectionDTO(50L, "doc.md", "S1:1", "背景", "缓存摘要")));
        deck.setRevision(1);
        return deck;
    }

    private static PptSlideDTO sampleReadySlide(int pageIndex, String title) {
        PptBlockDTO b = new PptBlockDTO();
        b.setId("b1");
        b.setType("text");
        b.setText("正文内容");
        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("block");
        root.setBlockId("b1");
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle(title);
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(b));
        return slide;
    }

    private static PptSlideDTO sampleReadyImageSlide(int pageIndex, String title, String blockId) {
        PptBlockDTO img = new PptBlockDTO();
        img.setId(blockId);
        img.setType("image");
        img.setImagePrompt("现代商业信息图风格，云原生微服务架构");
        img.setImageCaption("架构总览");
        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("block");
        root.setBlockId(blockId);
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle(title);
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(img));
        return slide;
    }
}
