package com.mcc.webagent.strategy.ppt.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QwenImageStrategyTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void derivesBailianMultimodalEndpointFromOpenAiCompatibleBaseUrl() {
        WebAgentProperties props = new WebAgentProperties();
        WebAgentProperties.ModelSlot chat = new WebAgentProperties.ModelSlot();
        chat.setProvider("openai");
        chat.setModel("qwen4-max");
        chat.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        props.getModels().getSlots().put(ModelSlotEnum.CHAT.getCode(), chat);

        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper);
        assertThat(strategy.getCode()).isEqualTo(QwenImageStrategy.CODE);
        assertThat(strategy.supports("QWEN")).isTrue();
        assertThat(strategy.resolveEndpoint(props.getPpt().getImage())).isEqualTo(
                "https://token-plan.cn-beijing.maas.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation");
    }

    @Test
    void buildsOfficialQwenImage30ProPayloadAndExtractsUrl() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper);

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
        QwenImageStrategy strategy = new QwenImageStrategy(props, new MockEnvironment(), mapper);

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
}
