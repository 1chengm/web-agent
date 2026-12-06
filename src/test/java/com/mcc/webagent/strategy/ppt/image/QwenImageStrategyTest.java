package com.mcc.webagent.strategy.ppt.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.ExternalHttpClientConfig;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.junit.jupiter.api.Test;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QwenImageStrategyTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final RetryTemplate fastRetryTemplate = ExternalHttpClientConfig.buildRetryTemplate(
            "test-image-gen", 2L, Duration.ofMillis(1), 1.0, Duration.ZERO, Duration.ofMillis(5));

    @Test
    void derivesBailianMultimodalEndpointFromOpenAiCompatibleBaseUrl() {
        WebAgentProperties props = new WebAgentProperties();
        WebAgentProperties.ModelSlot chat = new WebAgentProperties.ModelSlot();
        chat.setProvider("openai");
        chat.setModel("qwen4-max");
        chat.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        props.getModels().getSlots().put(ModelSlotEnum.CHAT.getCode(), chat);

        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper, fastRetryTemplate);
        assertThat(strategy.getCode()).isEqualTo(QwenImageStrategy.CODE);
        assertThat(strategy.supports("QWEN")).isTrue();
        assertThat(strategy.resolveEndpoint(props.getPpt().getImage())).isEqualTo(
                "https://token-plan.cn-beijing.maas.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation");
        assertThat(props.getPpt().getImage().getConcurrency()).isEqualTo(4);
        assertThat(props.getPpt().getImage().getTimeoutSeconds()).isEqualTo(300);
        assertThat(props.getPpt().getImage().getStageTimeoutSeconds()).isEqualTo(600);
        assertThat(props.getPpt().getImage().getStaggerDelayMs()).isEqualTo(500L);
        assertThat(props.getPpt().getImage().isPromptExtend()).isFalse();
        assertThat(props.getPpt().getImage().isSerialCompensationEnabled()).isTrue();
    }

    @Test
    void buildsOfficialQwenImage30ProPayloadAndExtractsUrl() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper, fastRetryTemplate);

        String reqJson = strategy.buildRequestJson("qwen-image-3.0-pro", "AI 智能体架构示意", "1280*720");
        JsonNode reqNode = mapper.readTree(reqJson);
        assertThat(reqNode.path("model").asText()).isEqualTo("qwen-image-3.0-pro");
        assertThat(reqNode.path("input").path("messages").get(0).path("content").get(0).path("text").asText())
                .isEqualTo("AI 智能体架构示意");
        assertThat(reqNode.path("parameters").path("size").asText()).isEqualTo("1280*720");
        assertThat(reqNode.path("parameters").path("watermark").asBoolean()).isFalse();

        String respJson = """
                {
                  "output": {
                    "choices": [
                      {
                        "message": {
                          "role": "assistant",
                          "content": [
                            { "image": "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/demo.png" }
                          ]
                        }
                      }
                    ]
                  }
                }
                """;
        assertThat(strategy.extractImageUrl(respJson))
                .contains("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/demo.png");
    }

    @Test
    void skipsGracefullyWhenMissingApiKeyAndAdaptsResolutionAndPrompt() {
        WebAgentProperties props = new WebAgentProperties();
        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper, fastRetryTemplate);

        PptThemeDTO theme = new PptThemeDTO();
        theme.setId("dark");
        PptImageStrategy.ImagePromptContext ctx = new PptImageStrategy.ImagePromptContext(
                "Java 技术路线学习框架",
                "阶段二：JVM 原理与内存模型",
                List.of("运行时结构：堆、栈、元空间职责边界", "垃圾回收：G1/ZGC 与堆参数调优"),
                "JVM 运行时分区示意",
                "纵向展示堆、虚拟机栈、元空间、方法区与程序计数器五层关系");

        assertThat(strategy.generate(ctx, theme, 480, 240)).isEmpty();
        assertThat(QwenImageStrategy.selectAdaptiveSize(480, 240)).isEqualTo("1280*720");
        assertThat(QwenImageStrategy.selectAdaptiveSize(220, 380)).isEqualTo("720*1280");
        assertThat(QwenImageStrategy.selectAdaptiveSize(300, 300)).isEqualTo("1024*1024");

        String diagramPrompt = QwenImageStrategy.buildContextualPrompt(ctx, theme);
        assertThat(diagramPrompt)
                .contains("Java 技术路线学习框架")
                .contains("阶段二：JVM 原理与内存模型")
                .contains("深邃午夜蓝背景")
                .contains("简体中文标签")
                .contains("绝不出现空线框")
                .doesNotContain("no text");

        PptThemeDTO editorial = new PptThemeDTO();
        editorial.setId("editorial");
        String coverPrompt = QwenImageStrategy.buildContextualPrompt(
                new PptImageStrategy.ImagePromptContext(null, null, List.of(), null, "手冲咖啡与晨光桌面静物"),
                editorial);
        assertThat(coverPrompt)
                .contains("暖米白杂志纸质背景")
                .contains("2.5D")
                .contains("无多余杂字与水印");
    }

    @Test
    @SuppressWarnings("unchecked")
    void retriesTwiceOn429ThrottlingAndSucceedsOnThirdAttempt() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setApiKey("sk-test-key");

        HttpClient mockHttp = mock(HttpClient.class);
        HttpResponse<String> resp429 = mock(HttpResponse.class);
        when(resp429.statusCode()).thenReturn(429);
        when(resp429.body()).thenReturn("{\"code\":\"Throttling.RateQuota\"}");

        HttpResponse<String> resp200 = mock(HttpResponse.class);
        when(resp200.statusCode()).thenReturn(200);
        when(resp200.body()).thenReturn("""
                {"output":{"choices":[{"message":{"content":[{"image":"https://img.example.com/ok.png"}]}}]}}
                """);

        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2};
        HttpResponse<byte[]> imgResp = mock(HttpResponse.class);
        when(imgResp.statusCode()).thenReturn(200);
        when(imgResp.body()).thenReturn(pngBytes);
        when(imgResp.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("image/png")), (a, b) -> true));

        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(resp429, resp429, resp200, imgResp);

        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper, mockHttp, fastRetryTemplate);
        PptImageStrategy.ImagePromptContext ctx = new PptImageStrategy.ImagePromptContext(
                "测试演示", "封面", List.of(), "封面插图", "精致 2.5D 商务插画");

        Optional<PptImageStrategy.ImageAsset> asset = strategy.generate(ctx, null, 480, 270);
        assertThat(asset).isPresent();
        assertThat(asset.get().contentType()).isEqualTo("image/png");
        assertThat(asset.get().bytes()).isEqualTo(pngBytes);
        // 2 次 429 重试 + 第 3 次 200 成功 + 1 次图片下载 = 共 4 次 HTTP 调用
        verify(mockHttp, times(4)).send(any(HttpRequest.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsFastWithoutRetryOnNonRetryable400() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setApiKey("sk-test-key");

        HttpClient mockHttp = mock(HttpClient.class);
        HttpResponse<String> resp400 = mock(HttpResponse.class);
        when(resp400.statusCode()).thenReturn(400);
        when(resp400.body()).thenReturn("{\"code\":\"InvalidParameter\"}");

        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(resp400);

        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper, mockHttp, fastRetryTemplate);
        PptImageStrategy.ImagePromptContext ctx = new PptImageStrategy.ImagePromptContext(
                "测试演示", "封面", List.of(), "封面插图", "精致 2.5D 商务插画");

        assertThat(strategy.generate(ctx, null, 480, 270)).isEmpty();
        verify(mockHttp, times(1)).send(any(HttpRequest.class), any());
    }
}
