package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.model.param.ArtifactQueryParam;
import com.mcc.webagent.model.param.ArtifactUpdateParam;
import com.mcc.webagent.model.po.ArtifactPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ArtifactManagerTest {

    private ArtifactMapper artifactMapper;
    private ObjectStorageManager storageManager;
    private ArtifactManager artifactManager;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ArtifactPO.class);
    }

    @BeforeEach
    void setUp() {
        artifactMapper = mock(ArtifactMapper.class);
        storageManager = mock(ObjectStorageManager.class);
        when(storageManager.isAvailable()).thenReturn(true);
        when(storageManager.defaultBucket()).thenReturn("web-agent");
        artifactManager = new ArtifactManager(artifactMapper, storageManager, new WebAgentProperties());
    }

    @Test
    void unifiedQueryAndUpdateWrappersShouldGuardEmptyConditionsAndExecuteStandardCrud() {
        ArtifactPO po = new ArtifactPO();
        po.setId(10L);
        po.setFilename("sales.csv");
        po.setBucket("web-agent");
        po.setObjectKey("attachments/1/sales.csv");
        po.setKind(ArtifactKindEnum.UPLOAD.getCode());
        po.setStatus(ArtifactStatusEnum.READY.getDbCode());
        when(artifactMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(po));
        when(storageManager.getObject("web-agent", "attachments/1/sales.csv"))
                .thenReturn(new ByteArrayInputStream("a,b\n1,2\n".getBytes(StandardCharsets.UTF_8)));

        // 1. 路径列表与字节灌入共享同一 listUploadArtifacts 查询源
        List<String> paths = artifactManager.listUploadTargetPaths(1L, 100L, List.of());
        assertEquals(List.of("uploads/sales.csv"), paths);

        List<ArtifactManager.StagedUploadFile> staged = artifactManager.listStagedUploadFiles(1L, 100L, List.of());
        assertEquals(1, staged.size());
        assertEquals("sales.csv", staged.get(0).safeFilename());
        assertEquals("a,b\n1,2\n", new String(staged.get(0).bytes(), StandardCharsets.UTF_8));
        verify(artifactMapper, times(2)).selectList(any(LambdaQueryWrapper.class));

        // 2. 无条件更新直接拦截为 0（防全表误更新），合法条件走实体 patch + 统一 whereWrapper（MyBatis-Plus 自动忽略 null）
        assertEquals(0, artifactManager.update(ArtifactUpdateParam.builder().status("ready").build()));

        when(artifactMapper.update(any(ArtifactPO.class), any(LambdaUpdateWrapper.class))).thenReturn(1);
        int updated = artifactManager.update(ArtifactUpdateParam.builder()
                .id(10L)
                .status(ArtifactStatusEnum.READY.getDbCode())
                .build());
        assertEquals(1, updated);
        verify(artifactMapper).update(any(ArtifactPO.class), any(LambdaUpdateWrapper.class));

        // 3. 标准 findOne 复用统一查询构建器
        ArtifactPO one = artifactManager.findOne(ArtifactQueryParam.builder()
                .siteId(5L)
                .kind(ArtifactKindEnum.SITE_SRC.getCode())
                .orderByIdAsc(Boolean.FALSE)
                .build());
        assertEquals(10L, one.getId());
    }

    @Test
    void artifactFileUtilsShouldNormalizeFilenameExtensionAndPreviewMode() {
        assertEquals("csv", ArtifactFileUtils.extractExtension("report.CSV"));
        assertEquals("csv", ArtifactFileUtils.resolvePreviewMode("csv"));
        assertEquals("docx", ArtifactFileUtils.resolvePreviewMode("docx"));
        assertEquals("excel", ArtifactFileUtils.resolvePreviewMode("xlsx"));
        assertEquals("excel", ArtifactFileUtils.resolvePreviewMode("xls"));
        assertEquals("pptx", ArtifactFileUtils.resolvePreviewMode("pptx"));
        assertTrue(ArtifactFileUtils.sanitizeFilename("../../bad:name?.txt", null).endsWith(".txt"));
    }

    @Test
    void listTurnImageBlocksShouldEncodeOnlySafeImagesAndSkipDocuments() {
        ArtifactPO img = new ArtifactPO();
        img.setId(21L);
        img.setFilename("question.JPG");
        img.setContentType("image/jpeg");
        img.setBucket("web-agent");
        img.setObjectKey("attachments/1/question.jpg");
        img.setSizeBytes(4L);
        img.setKind(ArtifactKindEnum.UPLOAD.getCode());
        img.setStatus(ArtifactStatusEnum.READY.getDbCode());

        ArtifactPO pdf = new ArtifactPO();
        pdf.setId(22L);
        pdf.setFilename("report.pdf");
        pdf.setContentType("application/pdf");
        pdf.setBucket("web-agent");
        pdf.setObjectKey("attachments/1/report.pdf");
        pdf.setSizeBytes(128L);
        pdf.setKind(ArtifactKindEnum.UPLOAD.getCode());
        pdf.setStatus(ArtifactStatusEnum.READY.getDbCode());

        when(artifactMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(img, pdf));
        when(storageManager.getObject("web-agent", "attachments/1/question.jpg"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));

        List<ArtifactManager.StagedUploadFile> images = artifactManager.listTurnImageFiles(1L, List.of(21L, 22L));
        assertEquals(1, images.size());
        assertEquals("image/jpeg", images.get(0).contentType());
        assertEquals(4L, images.get(0).sizeBytes());
        assertEquals("question.JPG", images.get(0).safeFilename());
    }
}
