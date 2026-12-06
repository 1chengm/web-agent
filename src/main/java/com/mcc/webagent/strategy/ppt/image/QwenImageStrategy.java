package com.mcc.webagent.strategy.ppt.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.ExternalHttpClientConfig;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.rpc.http.RetryableExternalHttpException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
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
 * 阿里云百炼千问多模态生图策略（{@code code = "qwen"}，默认 {@code qwen-image-3.0-pro}）。
 * <p>
 * 遵循 {@code POST /api/v1/services/aigc/multimodal-generation/generation} 协议：
 * 未显式指定 endpoint / apiKey 时自动从 {@code ppt}/{@code chat} 槽位推导同域端点并复用密钥；
 * 通过 Spring 7 原生 {@link RetryTemplate} 对 429/408/5xx 与临时网络超时执行默认 3 次指数退避重试；
 * 重试耗尽或遇不可重试错误时优雅降级返回 {@link Optional#empty()}。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Slf4j
@Component
public class QwenImageStrategy implements PptImageStrategy {

    public static final String CODE = "qwen";

    static final String MULTIMODAL_GENERATION_PATH =
            "/api/v1/services/aigc/multimodal-generation/generation";
    private static final String DEFAULT_DASHSCOPE_HOST = "https://dashscope.aliyuncs.com";
    private static final String DEFAULT_NEGATIVE_PROMPT =
            "watermark, logo, signature, blurry, distorted, low quality, messy garbled text, typos, "
                    + "ugly empty wireframe boxes, thin blank outline, empty rectangles, plain white grid, crude sketch";
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;

    private final WebAgentProperties properties;
    private final Environment environment;
    private final ObjectMapper jackson2;
    private final HttpClient httpClient;
    private final RetryTemplate retryTemplate;

    @Autowired
    public QwenImageStrategy(
            WebAgentProperties properties,
            Environment environment,
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2,
            @Qualifier("imageGenRetryTemplate") RetryTemplate retryTemplate) {
        this(properties, environment, jackson2, buildDefaultHttpClient(), retryTemplate);
    }

    QwenImageStrategy(
            WebAgentProperties properties,
            Environment environment,
            ObjectMapper jackson2,
            HttpClient httpClient,
            RetryTemplate retryTemplate) {
        this.properties = properties;
        this.environment = environment;
        this.jackson2 = jackson2;
        this.httpClient = httpClient != null ? httpClient : buildDefaultHttpClient();
        this.retryTemplate = retryTemplate != null
                ? retryTemplate
                : ExternalHttpClientConfig.buildRetryTemplate(
                        "ppt-image-gen",
                        ExternalHttpClientConfig.DEFAULT_MAX_RETRIES,
                        Duration.ofSeconds(3),
                        2.0,
                        Duration.ofMillis(750),
                        Duration.ofSeconds(15));
    }

    private static HttpClient buildDefaultHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String getCode() {
        return CODE;
    }

    @Override
    public Optional<ImageAsset> generate(
            ImagePromptContext ctx,
            PptThemeDTO theme,
            double widthPt,
            double heightPt) {

        WebAgentProperties.Ppt.Image cfg = properties.getPpt().getImage();
        if (cfg == null) {
            return Optional.empty();
        }
        String rawPrompt = (ctx != null && ctx.imagePrompt() != null && !ctx.imagePrompt().isBlank())
                ? ctx.imagePrompt().trim()
                : (ctx != null && ctx.imageCaption() != null ? ctx.imageCaption().trim() : "");
        if (rawPrompt.isBlank()) {
            return Optional.empty();
        }

        String apiKey = resolveApiKey(cfg);
        if (apiKey.isBlank()) {
            log.debug("跳过 qwen-image 配图生成：未解析到可用 API Key");
            return Optional.empty();
        }

        String endpoint = resolveEndpoint(cfg);
        String model = (cfg.getModel() != null && !cfg.getModel().isBlank())
                ? cfg.getModel().trim()
                : "qwen-image-3.0-pro";
        String size = selectAdaptiveSize(widthPt, heightPt);
        String enrichedPrompt = buildContextualPrompt(ctx, theme);
        int timeoutSec = cfg.getTimeoutSeconds() > 0 ? Math.max(15, cfg.getTimeoutSeconds()) : 300;

        try {
            String requestBody = buildRequestJson(model, enrichedPrompt, size, cfg.isPromptExtend());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .build();

            HttpResponse<String> response = executeWithRetry("qwen-image-generate", () -> {
                HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (RetryableExternalHttpException.isRetryableStatus(resp.statusCode())) {
                    throw new RetryableExternalHttpException(
                            resp.statusCode(),
                            "qwen-image 返回可重试状态码 " + resp.statusCode() + ": " + truncate(resp.body(), 200));
                }
                return resp;
            });

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("qwen-image 生图接口返回不可重试非 2xx：status={}, endpoint={}, body={}",
                        response.statusCode(), endpoint, truncate(response.body(), 300));
                return Optional.empty();
            }

            Optional<String> imageUrlOpt = extractImageUrl(response.body());
            if (imageUrlOpt.isEmpty()) {
                log.warn("qwen-image 响应未包含生成图片 URL：body={}", truncate(response.body(), 300));
                return Optional.empty();
            }

            String caption = (ctx != null && ctx.imageCaption() != null && !ctx.imageCaption().isBlank())
                    ? ctx.imageCaption().trim()
                    : rawPrompt;
            return downloadImageBytes(imageUrlOpt.get(), caption, Math.min(60, timeoutSec));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("qwen-image 生图请求被中断");
            return Optional.empty();
        } catch (RetryException re) {
            Throwable cause = re.getLastException() != null ? re.getLastException() : re;
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                log.warn("qwen-image 生图重试被中断");
                return Optional.empty();
            }
            log.warn("qwen-image 生图重试 {} 次后仍失败（已降级矢量占位）：endpoint={}, error={}",
                    re.getRetryCount(), endpoint, cause.getMessage());
            return Optional.empty();
        } catch (Exception e) {
            log.warn("qwen-image 生图调用失败（已降级矢量占位）：endpoint={}, error={}",
                    endpoint, e.getMessage());
            return Optional.empty();
        }
    }

    String buildRequestJson(String model, String promptText, String size) throws Exception {
        return buildRequestJson(model, promptText, size, false);
    }

    String buildRequestJson(String model, String promptText, String size, boolean promptExtend) throws Exception {
        Map<String, Object> textItem = Map.of("text", promptText);
        Map<String, Object> userMessage = new LinkedHashMap<>(2);
        userMessage.put("role", "user");
        userMessage.put("content", List.of(textItem));

        Map<String, Object> input = Map.of("messages", List.of(userMessage));

        Map<String, Object> parameters = new LinkedHashMap<>(6);
        parameters.put("prompt_extend", promptExtend);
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
            JsonNode results = root.path("output").path("results");
            if (results.isArray() && !results.isEmpty()) {
                String url = results.get(0).path("url").asText("");
                if (!url.isBlank()) {
                    return Optional.of(url.trim());
                }
            }
        } catch (Exception e) {
            log.warn("解析 qwen-image 响应 JSON 失败：{}", e.getMessage());
        }
        return Optional.empty();
    }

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

    static String buildContextualPrompt(ImagePromptContext ctx, PptThemeDTO theme) {
        String rawPrompt = (ctx != null && ctx.imagePrompt() != null) ? ctx.imagePrompt().trim() : "";
        String caption = (ctx != null && ctx.imageCaption() != null) ? ctx.imageCaption().trim() : "";
        String deckTitle = (ctx != null && ctx.deckTitle() != null) ? ctx.deckTitle().trim() : "";
        String slideTitle = (ctx != null && ctx.slideTitle() != null) ? ctx.slideTitle().trim() : "";
        List<String> points = (ctx != null && ctx.slideKeyPoints() != null) ? ctx.slideKeyPoints() : List.of();

        String themeId = (theme != null && theme.getId() != null)
                ? theme.getId().toLowerCase(Locale.ROOT)
                : "editorial";
        String paletteGuide = switch (themeId) {
            case "dark" -> "深邃午夜蓝背景(#0E1520)、卡片面(#16202E)、青碧荧光强调色(#4FD1C5)与柔白文字，现代深色科技发布会美学";
            case "corporate" -> "清朗浅灰白背景(#F8FAFC)、纯白圆角卡片、深海钴蓝主色(#1D4ED8)与浅蓝点缀，麦肯锡商业咨询级视觉";
            case "minimal" -> "纯净留白背景(#FFFFFF)、石墨黑主色(#111827)与精致细线条，瑞士极简平面设计风格";
            default -> "暖米白杂志纸质背景(#FBFAF6)、纯白微阴影圆角卡片、陶土红强调色(#B4432B)与鼠尾草绿(#3F6B5E)点缀，高级编辑部视觉质感";
        };

        String combinedText = (rawPrompt + " " + caption + " " + slideTitle).toLowerCase(Locale.ROOT);
        boolean isTechnicalDiagram = combinedText.matches(
                ".*(架构|示意|分区|流程|路线|模型|台阶|拓扑|原理|层级|结构|框架|闭环|链路|对比|内存|jvm|diagram|architecture|flow|roadmap|pipeline).*");

        StringBuilder sb = new StringBuilder(400);
        sb.append("为专业中文 PPT 演示文稿设计一张高质量配图。");
        if (!deckTitle.isBlank()) {
            sb.append("整份演示主题：《").append(deckTitle).append("》。");
        }
        if (!slideTitle.isBlank()) {
            sb.append("当前页主题：").append(slideTitle).append("。");
        }
        if (!points.isEmpty()) {
            sb.append("页面核心内容参考：")
                    .append(String.join("；", points.subList(0, Math.min(4, points.size()))))
                    .append("。");
        }
        if (!caption.isBlank()) {
            sb.append("配图标题/意图：").append(caption).append("。");
        }
        sb.append("具体画面要求：").append(rawPrompt).append("。");
        sb.append("视觉主题与配色规范：").append(paletteGuide).append("。");

        if (isTechnicalDiagram) {
            sb.append("美术规范：专业级 Keynote/麦肯锡中文技术信息图与分层架构图，采用实色浅底圆角模块卡片（柔和微阴影与清晰色彩层次分区）、现代精致线性图标、有方向性的彩色连接箭头与严格网格对齐。")
                    .append("每个模块必须清晰排布准确的简体中文标签与简短副标题（字体锐利现代、高对比度、绝不出现空线框或乱码），画面充实美观、比例协调、无水印。");
        } else {
            sb.append("美术规范：国际设计杂志级商业插画或精致 2.5D 等距立体视觉，主体造型饱满立体、色彩克制高级、具备细腻材质纹理与柔和棚拍光影景深，")
                    .append("画面充实不空洞、直接适配 PPT 视觉卡片，无多余杂字与水印。");
        }
        return sb.toString();
    }

    private Optional<ImageAsset> downloadImageBytes(String url, String caption, int timeoutSec) {
        try {
            HttpRequest getReq = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = executeWithRetry("qwen-image-download", () -> {
                HttpResponse<byte[]> r = httpClient.send(getReq, HttpResponse.BodyHandlers.ofByteArray());
                if (RetryableExternalHttpException.isRetryableStatus(r.statusCode())) {
                    throw new RetryableExternalHttpException(
                            r.statusCode(), "下载 qwen-image 图片返回可重试状态码 " + r.statusCode());
                }
                return r;
            });
            if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null || resp.body().length == 0) {
                log.warn("下载 qwen-image 生成图片失败：status={}, url={}", resp.statusCode(), truncate(url, 120));
                return Optional.empty();
            }
            byte[] bytes = resp.body();
            if (bytes.length > MAX_IMAGE_BYTES) {
                log.warn("qwen-image 生成图片体积超限（{} bytes），已忽略", bytes.length);
                return Optional.empty();
            }
            String contentType = detectContentType(bytes, resp.headers().firstValue("Content-Type").orElse(""));
            return Optional.of(new ImageAsset(bytes, contentType, caption));
        } catch (RetryException re) {
            Throwable cause = re.getLastException() != null ? re.getLastException() : re;
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
            log.warn("下载 qwen-image 图片字节重试 {} 次后失败：{}", re.getRetryCount(), cause.getMessage());
            return Optional.empty();
        } catch (Exception e) {
            log.warn("下载 qwen-image 图片字节异常：{}", e.getMessage());
            return Optional.empty();
        }
    }

    private <T> T executeWithRetry(String opName, CheckedSupplier<T> action) throws RetryException {
        return retryTemplate.execute(new Retryable<T>() {
            @Override
            public T execute() throws Throwable {
                return action.get();
            }

            @Override
            public String getName() {
                return opName;
            }
        });
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    private String resolveApiKey(WebAgentProperties.Ppt.Image cfg) {
        return firstNonBlank(
                cfg.getApiKey(),
                getSlotApiKey(ModelSlotEnum.PPT),
                getSlotApiKey(ModelSlotEnum.CHAT),
                readEnv("OPENAI_API_KEY"),
                readEnv("OPENAI-API"),
                properties.getDashscope().getApiKey());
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
            return v != null ? v.trim() : "";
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
