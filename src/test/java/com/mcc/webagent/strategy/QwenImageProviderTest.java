package com.mcc.webagent.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class QwenImageProviderTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void derivesBailianMultimodalEndpointFromOpenAiCompatibleBaseUrl() {
        WebAgentProperties props = new WebAgentProperties();
        WebAgentProperties.ModelSlot chat = new WebAgentProperties.ModelSlot();
        chat.setProvider("openai");
        chat.setModel("qwen4-max");
        chat.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        props.getModels().getSlots().put(ModelSlotEnum.CHAT.getCode(), chat);

        QwenImageProvider provider = new QwenImageProvider(props, new MockEnvironment(), mapper);
        String endpoint = provider.resolveEndpoint(props.getPpt().getImage());
        assertThat(endpoint).isEqualTo(
                "https://token-plan.cn-beijing.maas.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation");
    }

    @Test
    void buildsOfficialQwenImage30ProPayloadAndExtractsUrl() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        QwenImageProvider provider = new QwenImageProvider(props, new MockEnvironment(), mapper);

        String reqJson = provider.buildRequestJson("qwen-image-3.0-pro", "AI 智能体架构示意", "1280*720");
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
        assertThat(provider.extractImageUrl(respJson))
                .contains("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/demo.png");
    }

    @Test
    void skipsGracefullyWhenDisabledOrMissingApiKeyAndAdaptsResolution() {
        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setEnabled(false);
        QwenImageProvider provider = new QwenImageProvider(props, new MockEnvironment(), mapper);

        PptThemeDTO theme = new PptThemeDTO();
        theme.setId("dark");
        assertThat(provider.resolveImageBytes("科技数据大屏", theme, 480, 240)).isEmpty();
        assertThat(QwenImageProvider.selectAdaptiveSize(480, 240)).isEqualTo("1280*720");
        assertThat(QwenImageProvider.selectAdaptiveSize(220, 380)).isEqualTo("720*1280");
        assertThat(QwenImageProvider.selectAdaptiveSize(300, 300)).isEqualTo("1024*1024");
        assertThat(QwenImageProvider.buildThemeAwarePrompt("架构图", theme))
                .contains("midnight navy")
                .contains("no watermark");
    }
}
