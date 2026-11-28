package com.mcc.webagent.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 基于阿里云百炼千问图像生成模型（默认 {@code qwen-image-3.0-pro}）的 PPT 配图生成策略。
 * <p>
 * 遵循官方文档 {@code POST /api/v1/services/aigc/multimodal-generation/generation} 协议：
 * 若未单独指定 {@code webagent.ppt.image.endpoint} 与 {@code api-key}，
 * 自动从已配置的 OpenAI 兼容网关 {@code base-url}（如 {@code https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1}）
 * 推导出同域多模态生图端点并复用同一 API Key；调用失败或未启用时优雅降级返回 {@link Optional#empty()}。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Primary
@Component
public class QwenImageProvider implements PptImageProvider {

    private static final Logger logger = LoggerFactory.getLogger(QwenImageProvider.class);

    static final String MULTIMODAL_GENERATION_PATH =
            "/api/v1/services/aigc/multimodal-generation/generation";
    private static final String DEFAULT_DASHSCOPE_HOST = "https://dashscope.aliyuncs.com";
    private static final String DEFAULT_NEGATIVE_PROMPT =
            "text, letters, watermark, logo, signature, blurry, distorted, low quality, cluttered";
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;

    private final WebAgentProperties properties;
    private final Environment environment;
    private final ObjectMapper jackson2;
    private final HttpClient httpClient;

    public QwenImageProvider(
            WebAgentProperties properties,
            Environment environment,
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2) {
        this.properties = properties;
        this.environment = environment;
        this.jackson2 = jackson2;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public Optional<ImageAsset> resolveImageBytes(String prompt, PptThemeDTO theme) {
        return resolveImageBytes(prompt, theme, 420.0, 260.0);
    }

    @Override
    public Optional<ImageAsset> resolveImageBytes(
            String prompt, PptThemeDTO theme, double widthPt, double heightPt) {

        WebAgentProperties.Ppt.Image cfg = properties.getPpt().getImage();
        if (cfg == null || !cfg.isEnabled()) {
            return Optional.empty();
        }
        if (prompt == null || prompt.isBlank()) {
            return Optional.empty();
        }

        String apiKey = resolveApiKey(cfg);
        if (apiKey.isBlank()) {
            logger.debug("跳过 qwen-image 配图生成：未解析到可用 API Key");
            return Optional.empty();
        }

        String endpoint = resolveEndpoint(cfg);
        String model = (cfg.getModel() != null && !cfg.getModel().isBlank())
                ? cfg.getModel().trim()
                : "qwen-image-3.0-pro";
        String size = selectAdaptiveSize(widthPt, heightPt);
        String enrichedPrompt = buildThemeAwarePrompt(prompt.trim(), theme);
        int timeoutSec = Math.max(15, cfg.getTimeoutSeconds());

        try {
            String requestBody = buildRequestJson(model, enrichedPrompt, size);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("qwen-image 生图接口返回非 2xx：status={}, endpoint={}, body={}",
                        response.statusCode(), endpoint, truncate(response.body(), 300));
                return Optional.empty();
            }

            Optional<String> imageUrlOpt = extractImageUrl(response.body());
            if (imageUrlOpt.isEmpty()) {
                logger.warn("qwen-image 响应未包含生成图片 URL：body={}", truncate(response.body(), 300));
                return Optional.empty();
            }

            return downloadImageBytes(imageUrlOpt.get(), prompt.trim(), timeoutSec);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            logger.warn("qwen-image 生图请求被中断");
            return Optional.empty();
        } catch (Exception e) {
            logger.warn("qwen-image 生图调用失败（已降级矢量占位）：endpoint={}, error={}",
                    endpoint, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 构造符合百炼千问多模态图像生成规范的请求体 JSON。
     */
    String buildRequestJson(String model, String promptText, String size) throws Exception {
        Map<String, Object> textItem = Map.of("text", promptText);
        Map<String, Object> userMessage = new LinkedHashMap<>(2);
        userMessage.put("role", "user");
        userMessage.put("content", List.of(textItem));

        Map<String, Object> input = Map.of("messages", List.of(userMessage));

        Map<String, Object> parameters = new LinkedHashMap<>(6);
        parameters.put("prompt_extend", Boolean.TRUE);
        parameters.put("size", size);
        parameters.put("n", 1);
        parameters.put("negative_prompt", DEFAULT_NEGATIVE_PROMPT);
        parameters.put("watermark", Boolean.FALSE);

        Map<String, Object> root = new LinkedHashMap<>(4);
        root.put("model", model);
        root.put("input", input);
        root.put("parameters", parameters);
        return jackson2.writeValueAsString(root);
    }

    /**
     * 解析百炼多模态生图响应中的图片临时 URL（兼容 {@code output.choices[0].message.content[*].image}）。
     */
    Optional<String> extractImageUrl(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = jackson2.readTree(responseBody);
            JsonNode choices = root.path("output").path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode content = choices.get(0).path("message").path("content");
                if (content.isArray()) {
                    for (JsonNode item : content) {
                        String url = item.path("image").asText("");
                        if (!url.isBlank()) {
                            return Optional.of(url.trim());
                        }
                    }
                }
            }
            // 兼容异步或扁平 results[0].url 形态
            JsonNode results = root.path("output").path("results");
            if (results.isArray() && !results.isEmpty()) {
                String url = results.get(0).path("url").asText("");
                if (!url.isBlank()) {
                    return Optional.of(url.trim());
                }
            }
        } catch (Exception e) {
            logger.warn("解析 qwen-image 响应 JSON 失败：{}", e.getMessage());
        }
        return Optional.empty();
    }

    /**
     * 解析生图端点：优先显式配置，其次从 {@code ppt} / {@code chat} 槽位的 OpenAI 兼容 {@code base-url} 自动推导。
     */
    String resolveEndpoint(WebAgentProperties.Ppt.Image cfg) {
        if (cfg.getEndpoint() != null && !cfg.getEndpoint().isBlank()) {
            return cfg.getEndpoint().trim();
        }
        String slotBase = firstNonBlank(
                getSlotBaseUrl(ModelSlotEnum.PPT),
                getSlotBaseUrl(ModelSlotEnum.CHAT),
                properties.getDashscope().getBaseUrl());
        if (!slotBase.isBlank()) {
            return deriveMultimodalEndpoint(slotBase);
        }
        return DEFAULT_DASHSCOPE_HOST + MULTIMODAL_GENERATION_PATH;
    }

    static String deriveMultimodalEndpoint(String baseUrl) {
        String clean = baseUrl.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.endsWith(MULTIMODAL_GENERATION_PATH)) {
            return clean;
        }
        for (String suffix : new String[]{"/compatible-mode/v1", "/compatible-mode", "/api/v1", "/v1"}) {
            if (clean.endsWith(suffix)) {
                clean = clean.substring(0, clean.length() - suffix.length());
                break;
            }
        }
        return clean + MULTIMODAL_GENERATION_PATH;
    }

    static String selectAdaptiveSize(double widthPt, double heightPt) {
        if (widthPt <= 0 || heightPt <= 0) {
            return "1280*720";
        }
        double ratio = widthPt / heightPt;
        if (ratio >= 1.25) {
            return "1280*720";
        }
        if (ratio <= 0.8) {
            return "720*1280";
        }
        return "1024*1024";
    }

    static String buildThemeAwarePrompt(String rawPrompt, PptThemeDTO theme) {
        String themeId = (theme != null && theme.getId() != null)
                ? theme.getId().toLowerCase(Locale.ROOT)
                : "editorial";
        String styleMood = switch (themeId) {
            case "dark" -> "sleek futuristic dark midnight navy (#0E1520) tech visual with subtle cyan (#4FD1C5) lighting, clean minimalist presentation illustration";
            case "corporate" -> "clean modern business isometric graphic on crisp light background (#F8FAFC) with cobalt blue (#1D4ED8) accents, executive presentation visual";
            case "minimal" -> "ultra-clean minimalist architectural illustration on pure white background with subtle graphite lines, Swiss editorial style";
            default -> "warm minimalist editorial illustration on soft ivory background (#FBFAF6) with subtle terracotta (#B4432B) and sage accents, refined presentation graphic";
        };
        return rawPrompt + ", " + styleMood + ", crisp vector-like studio quality, balanced negative space, strictly no text, no letters, no numbers, no watermark";
    }

    private Optional<ImageAsset> downloadImageBytes(String url, String caption, int timeoutSec) {
        try {
            HttpRequest getReq = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(getReq, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null || resp.body().length == 0) {
                logger.warn("下载 qwen-image 生成图片失败：status={}, url={}", resp.statusCode(), truncate(url, 120));
                return Optional.empty();
            }
            byte[] bytes = resp.body();
            if (bytes.length > MAX_IMAGE_BYTES) {
                logger.warn("qwen-image 生成图片体积超限（{} bytes），已忽略", bytes.length);
                return Optional.empty();
            }
            String contentType = detectContentType(bytes, resp.headers().firstValue("Content-Type").orElse(""));
            return Optional.of(new ImageAsset(bytes, contentType, caption));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            logger.warn("下载 qwen-image 图片字节异常：{}", e.getMessage());
            return Optional.empty();
        }
    }

    private String resolveApiKey(WebAgentProperties.Ppt.Image cfg) {
        String key = firstNonBlank(
                cfg.getApiKey(),
                getSlotApiKey(ModelSlotEnum.PPT),
                getSlotApiKey(ModelSlotEnum.CHAT),
                readEnv("OPENAI_API_KEY"),
                readEnv("OPENAI-API"),
                properties.getDashscope().getApiKey());
        return key;
    }

    private String getSlotBaseUrl(ModelSlotEnum slot) {
        Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
        WebAgentProperties.ModelSlot s = slots != null ? slots.get(slot.getCode()) : null;
        return s != null && s.getBaseUrl() != null ? s.getBaseUrl() : "";
    }

    private String getSlotApiKey(ModelSlotEnum slot) {
        Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
        WebAgentProperties.ModelSlot s = slots != null ? slots.get(slot.getCode()) : null;
        return s != null && s.getApiKey() != null ? s.getApiKey() : "";
    }

    private String readEnv(String key) {
        if (environment != null) {
            String v = environment.getProperty(key);
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        String sys = System.getenv(key);
        return sys != null ? sys.trim() : "";
    }

    private static String detectContentType(byte[] bytes, String headerCt) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (bytes.length >= 8 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (headerCt != null && headerCt.toLowerCase(Locale.ROOT).contains("jpeg")) {
            return "image/jpeg";
        }
        return "image/png";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
