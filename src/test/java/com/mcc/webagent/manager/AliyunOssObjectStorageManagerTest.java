package com.mcc.webagent.manager;

import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.ObjectMetadata;
import com.mcc.autoconfigure.AgentScopeAutoConfiguration;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.oss.OssSnapshotSpec;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.time.Duration;
import java.util.Date;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AliyunOssObjectStorageManager} 与官方 {@link OssSnapshotSpec} 自动装配单元测试。
 *
 * @author web-agent
 * @since 2026-12-22
 */
class AliyunOssObjectStorageManagerTest {

    @Test
    void delegatesCrudAndPresignedGetUrlToAliyunOssClient() throws Exception {
        OSS oss = mock(OSS.class);
        when(oss.doesBucketExist("epsilon-prod")).thenReturn(false);
        when(oss.doesObjectExist("epsilon-prod", "attachments/a.csv")).thenReturn(true);
        OSSObject ossObject = new OSSObject();
        ossObject.setObjectContent(new ByteArrayInputStream("col1,col2".getBytes(StandardCharsets.UTF_8)));
        when(oss.getObject("epsilon-prod", "attachments/a.csv")).thenReturn(ossObject);
        when(oss.generatePresignedUrl(eq("epsilon-prod"), eq("attachments/a.csv"), any(Date.class), eq(HttpMethod.GET)))
                .thenReturn(URI.create("https://epsilon-prod.oss-cn-hangzhou.aliyuncs.com/attachments/a.csv?Expires=123").toURL());

        AliyunOssObjectStorageManager manager = new AliyunOssObjectStorageManager(oss, "epsilon-prod");
        assertThat(manager.defaultBucket()).isEqualTo("epsilon-prod");
        manager.ensureBucket("epsilon-prod");
        verify(oss).createBucket("epsilon-prod");

        byte[] bytes = "col1,col2".getBytes(StandardCharsets.UTF_8);
        manager.putBytes("attachments/a.csv", bytes, "text/csv");
        ArgumentCaptor<ObjectMetadata> metaCaptor = ArgumentCaptor.forClass(ObjectMetadata.class);
        verify(oss).putObject(eq("epsilon-prod"), eq("attachments/a.csv"), any(java.io.InputStream.class), metaCaptor.capture());
        assertThat(metaCaptor.getValue().getContentLength()).isEqualTo(bytes.length);
        assertThat(metaCaptor.getValue().getContentType()).isEqualTo("text/csv");

        assertThat(manager.exists("attachments/a.csv")).isTrue();
        try (var in = manager.getObject("attachments/a.csv")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("col1,col2");
        }

        Optional<String> url = manager.presignGetUrl("attachments/a.csv", Duration.ofMinutes(3));
        assertThat(url).isPresent();
        assertThat(url.get()).contains("oss-cn-hangzhou.aliyuncs.com/attachments/a.csv");

        manager.deleteObject("attachments/a.csv");
        verify(oss).deleteObject("epsilon-prod", "attachments/a.csv");

        assertThatThrownBy(() -> new AliyunOssObjectStorageManager(oss, "").putBytes(" ", "a.csv", bytes, "text/csv"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void mixesOfficialOssSnapshotSpecIntoDistributedStoreWhenOssEnabled() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        Statement stmt = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(conn.createStatement()).thenReturn(stmt);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");

        OSS oss = mock(OSS.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<OSS> ossProvider = mock(ObjectProvider.class);
        when(ossProvider.getIfAvailable()).thenReturn(oss);

        WebAgentProperties props = new WebAgentProperties();
        props.getStorage().setProvider("oss");
        props.getStorage().getOss().setBucket("epsilon-prod");
        props.getStorage().getOss().setSnapshotPrefix("sandbox-snapshots/");

        AgentScopeAutoConfiguration autoConfig = new AgentScopeAutoConfiguration();
        DistributedStore store = autoConfig.distributedStore(dataSource, ossProvider, props);

        assertThat(store.agentStateStore()).isNotNull();
        assertThat(store.baseStore()).isNotNull();
        assertThat(store.sandboxExecutionGuard()).isNotNull();
        assertThat(store.sandboxSnapshotSpec()).isInstanceOf(OssSnapshotSpec.class);
    }
}
