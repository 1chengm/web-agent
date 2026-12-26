package com.mcc.webagent.config;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Web-Agent 统一业务配置属性绑定类（前缀 {@code webagent}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@ConfigurationProperties(prefix = "webagent")
public class WebAgentProperties {

    /**
     * DashScope 默认配置（兼容兜底）。
     */
    private DashScope dashscope = new DashScope();

    /**
     * 多槽位大模型配置（chat / task / memory / ppt / router / compact）。
     */
    private Models models = new Models();

    /**
     * MinIO 对象存储配置（兼容本地开发与历史配置）。
     */
    private Minio minio = new Minio();

    /**
     * 对象存储统一路由与阿里云 OSS 配置（{@code provider = minio | oss}）。
     */
    private Storage storage = new Storage();

    /**
     * JWT 令牌与认证 Cookie 配置。
     */
    private Jwt jwt = new Jwt();

    /**
     * 敏感凭据加密安全配置（AES-256-GCM）。
     */
    private Security security = new Security();

    /**
     * 通用资源配额默认阈值与等级基线配置。
     */
    private Quota quota = new Quota();

    /**
     * 邮件验证码发信与风控配置。
     */
    private Mail mail = new Mail();

    /**
     * 第三方 OAuth 2.0 授权登录与绑定配置。
     */
    private OAuth oauth = new OAuth();

    /**
     * 静态站点构建产物与托管配置。
     */
    private Site site = new Site();

    /**
     * 沙箱运行参数与资源限额配置。
     */
    private Sandbox sandbox = new Sandbox();

    /**
     * PostgreSQL 运行时 Skill 仓库与 Git 导入管理配置。
     */
    private Skill skill = new Skill();

    /**
     * 对话轮次 SSE 流与输入限长配置。
     */
    private Turn turn = new Turn();

    /**
     * PPT 生成模块并发度、自纠次数与默认主题配置。
     */
    private Ppt ppt = new Ppt();

    /**
     * IM 多渠道接入配置（飞书官方长连接 + QQ 开放平台机器人）。
     */
    private Channel channel = new Channel();

    /**
     * DashScope 平台全局配置项。
     */
    @Data
    public static class DashScope {
        private String apiKey = "";
        private String baseUrl = "";
    }

    /**
     * 多槽位模型路由配置容器。
     */
    @Data
    public static class Models {
        private Map<String, ModelSlot> slots = new LinkedHashMap<>();
    }

    /**
     * 单个模型槽位连接参数。
     */
    @Data
    public static class ModelSlot {
        private String provider = "openai";
        private String model = "";
        private String baseUrl = "";
        private String apiKey = "";
        /** 模型上下文窗口上限（token 数，<= 0 时回退模型内置窗口或默认 1_000_000）。 */
        private int contextWindow = 0;
    }

    /**
     * MinIO 连接配置。
     */
    @Data
    public static class Minio {
        private String endpoint = "http://localhost:9000";
        private String accessKey = "";
        private String secretKey = "";
        private String bucket = "web-agent";
        /**
         * 上传文件的完整公网访问前缀（如 {@code http://8.156.40.181}），
         * 为空时回退为 {@code endpoint + "/" + bucket}。
         */
        private String publicBaseUrl = "";

        /**
         * 上传文件的对外访问前缀，指向本服务的公开读接口（如 {@code http://8.156.40.181}）；
         * 配置后上传返回 {@code {publicBaseUrl}/api/files/view/{objectKey}}，无需直接暴露 MinIO。
         */
        private String serveBaseUrl = "";
    }

    /**
     * 统一对象存储路由与阿里云 OSS 配置（前缀 {@code webagent.storage}）。
     */
    @Data
    public static class Storage {
        /**
         * 对象存储提供方：{@code minio}（默认，兼容本地开发）或 {@code oss}（阿里云 OSS）。
         */
        private String provider = "minio";
        private Oss oss = new Oss();

        /**
         * 阿里云 OSS 连接与快照归档配置（前缀 {@code webagent.storage.oss}）。
         */
        @Data
        public static class Oss {
            private String endpoint = "";
            private String accessKeyId = "";
            private String accessKeySecret = "";
            private String bucket = "";
            private String snapshotPrefix = "sandbox-snapshots/";
            private String publicBaseUrl = "";
            private String serveBaseUrl = "";
        }
    }

    /**
     * JWT 签发与 Cookie 配置。
     */
    @Data
    public static class Jwt {
        private String secret = "";
        private long ttlSeconds = 604800L;
        private String cookieName = "access_token";
    }

    /**
     * 敏感凭据加密安全配置（前缀 {@code webagent.security}）。
     */
    @Data
    public static class Security {
        /** AES-256-GCM 加密主密钥（留空时从 {@code webagent.jwt.secret} 域分离派生）。 */
        private String cryptoSecret = "";
    }

    /**
     * 通用资源配额默认参数与各等级基线（前缀 {@code webagent.quota}）。
     */
    @Data
    public static class Quota {
        private long defaultFreezeTokens = 50_000L;
        private long minRequiredTokens = 1_000L;
        private double cacheReadDiscount = 0.2d;
        private long stepOverdraftBufferTokens = 50_000L;
        private Map<String, Long> tierDefaults = new LinkedHashMap<>(Map.of(
                "1", 5_000_000L,
                "2", 50_000_000L));

        /**
         * 解析指定配额等级对应的默认基线额度（0 级无限返回 0L）。
         */
        public long resolveTierBaseline(int tierCode) {
            if (tierCode == 0) {
                return 0L;
            }
            if (tierDefaults != null) {
                Long configured = tierDefaults.get(String.valueOf(tierCode));
                if (configured != null && configured >= 0L) {
                    return configured;
                }
            }
            return tierCode == 2 ? 50_000_000L : 5_000_000L;
        }
    }

    /**
     * 邮件发信策略与验证码风控配置（前缀 {@code webagent.mail}）。
     */
    @Data
    public static class Mail {
        private String provider = "console";
        private String fromAddress = "no-reply@epsilon.beauty";
        private String fromName = "Epsilon";
        private String siteUrl = "https://www.epsilon.beauty";
        private String logoUrl = "";
        private int codeTtlSeconds = 300;
        private int cooldownSeconds = 60;
        private int dailyEmailLimit = 20;
        private int dailyIpLimit = 60;
        private int maxVerifyAttempts = 5;
        private Smtp smtp = new Smtp();
        private Resend resend = new Resend();

        @Data
        public static class Smtp {
            private String host = "";
            private int port = 465;
            private String username = "";
            private String password = "";
            private boolean sslEnabled = true;
            private boolean starttlsEnabled = false;
            private int connectTimeoutMs = 10_000;
            private int readTimeoutMs = 10_000;
        }

        @Data
        public static class Resend {
            private String apiKey = "";
            private String endpoint = "https://api.resend.com/emails";
        }
    }

    /**
     * 第三方 OAuth 2.0 配置（前缀 {@code webagent.oauth}）。
     */
    @Data
    public static class OAuth {
        private int stateTtlSeconds = 600;
        private int timeoutSeconds = 15;
        private Github github = new Github();
        private Qq qq = new Qq();

        @Data
        public static class Github {
            private boolean enabled = false;
            private String clientId = "";
            private String clientSecret = "";
            private String redirectUri = "http://localhost:5173/oauth/github/callback";
        }

        @Data
        public static class Qq {
            private boolean enabled = false;
            private String clientId = "";
            private String clientSecret = "";
            private String redirectUri = "http://localhost:5173/oauth/qq/callback";
            private boolean unionIdEnabled = false;
        }
    }

    /**
     * 静态站点托管目录、沙箱域名与产物阈值配置。
     */
    @Data
    public static class Site {
        private String rootDir = "/data";
        private String sandboxOrigin = "";
        private int maxLocalVersions = 10;
        private int maxFiles = 500;
        private long maxTotalBytes = 50L * 1024 * 1024;
        private boolean devStaticServing = false;

        /**
         * 返回去除尾部斜杠的沙箱根源地址。
         */
        public String resolveSandboxOrigin() {
            if (!StringUtils.hasText(sandboxOrigin)) {
                return "";
            }
            String trimmed = sandboxOrigin.trim();
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        }
    }

    /**
     * 沙箱引擎、镜像、配额与并发锁配置。
     */
    @Data
    public static class Sandbox {
        /**
         * 沙箱执行引擎提供方（{@code docker} / {@code agentrun}，默认 {@code docker}）。
         */
        private String provider = "docker";
        private String image = "webagent/task-sandbox:v1";
        /**
         * 可选显式工作区根目录（留空时由各沙箱策略使用各自安全默认值：Docker 为 {@code /workspace}，AgentRun 为 {@code /tmp/workspace}）。
         */
        private String workspaceRoot = "";
        private String network = "none";
        private long cpuCount = 1L;
        private long memorySizeBytes = 1L << 30;
        private int maxIters = 80;
        private int execTimeoutSeconds = 180;

        /**
         * 单次工具调用的最长等待时间（秒，默认 20 分钟）。
         * 覆盖长脚本执行、批量文件处理或 Vue 构建校验的完整耗时。
         */
        private int toolTimeoutSeconds = 1200;

        /**
         * 按沙箱引擎划分的全局最大并发沙箱数（基于单一 Redis Hash 管控，默认 {@code docker=2}、{@code agentrun=10}）。
         */
        private Map<String, Integer> maxConcurrent = new LinkedHashMap<>(Map.of("docker", 2, "agentrun", 10));
        private long maxWorkspaceFileBytes = 20L * 1024 * 1024;
        private int maxWorkspaceFilesPerTurn = 10;
        private Map<String, String> env = new LinkedHashMap<>(Map.of("CI", "1"));
        private AgentRun agentrun = new AgentRun();

        /**
         * 阿里云 AgentRun 云沙箱最小必填配置（超时、重试、空闲回收等均沿用 SDK 官方推荐默认值）。
         */
        @Data
        public static class AgentRun {
            private String apiKey = "";
            private String accountId = "";
            private String region = "cn-hangzhou";
            private String templateName = "";
            private String mcpServerUrl = "";
            private String dataPlaneBaseUrl = "";
        }
    }

    /**
     * PostgreSQL Skill 仓库、本地投影缓存与 Git 导入配置（前缀 {@code webagent.skill}）。
     */
    @Data
    public static class Skill {
        private String schemaName = "public";
        private String skillsTableName = "agentscope_skills";
        private String resourcesTableName = "agentscope_skill_resources";
        private String cacheRootDir = "";
        private String gitCacheRootDir = "";
        private long routerSummaryTtlSeconds = 60L;
        private int maxResourceBytes = 1_048_576;
    }

    /**
     * 对话轮次 SSE 事件流与心跳配置。
     */
    @Data
    public static class Turn {
        private long streamMaxLen = 20_000L;
        private long streamTtlSeconds = 3600L;
        private long heartbeatIntervalSeconds = 15L;
        private long deltaCoalesceMs = 40L;
        private int maxContentLength = 100_000;
    }

    /**
     * PPT 演示文稿生成与排版配置。
     */
    @Data
    public static class Ppt {
        private int slideConcurrency = 6;
        private int maxSlideRepairAttempts = 1;
        private String defaultThemeId = "editorial";
        private int maxSlides = 20;
        private Image image = new Image();

        /**
         * PPT 配图并发生成配置（默认使用阿里云百炼千问 {@code qwen-image-3.0-pro}，
         * 未单独指定 endpoint / apiKey 时自动复用 {@code ppt} / {@code chat} 槽位的 OpenAI 兼容网关域名与密钥）。
         */
        @Data
        public static class Image {
            private boolean enabled = true;
            private String provider = "qwen";
            private String model = "qwen-image-3.0-pro";
            private String endpoint = "";
            private String apiKey = "";
            private int concurrency = 4;
            private int timeoutSeconds = 300;
            private int stageTimeoutSeconds = 600;
            private long staggerDelayMs = 500L;
            private boolean promptExtend = false;
            private boolean serialCompensationEnabled = true;
        }
    }

    /**
     * IM 多渠道接入配置（前缀 {@code webagent.channel}）。
     */
    @Data
    public static class Channel {
        private String publicBaseUrl = "https://www.epsilon.beauty";
        private int bindCodeTtlSeconds = 300;
        private long downloadSignTtlSeconds = 86400L;
        private String downloadSignSecret = "";
        private Long groupBotUserId;
        private boolean allowUnboundGroupChat = true;
        private int groupHourlyChatLimit = 60;
        private int groupHourlyPptLimit = 5;
        private int groupHourlyTaskLimit = 3;
        private Feishu feishu = new Feishu();
        private QqBot qqBot = new QqBot();
        private Router router = new Router();

        /**
         * 判断指定 IM 渠道是否已在配置中启用且凭据完整（全链路唯一配置真源，供网关与出站路由器共用）。
         */
        public boolean isChannelEnabled(ChannelTypeEnum channelType) {
            if (channelType == null) {
                return false;
            }
            return switch (channelType) {
                case FEISHU -> feishu != null && feishu.isConfigured();
                case QQ_BOT -> qqBot != null && qqBot.isConfigured();
                default -> false;
            };
        }

        /**
         * 返回指定 IM 渠道配置的机器人应用 ID（未配置时返回空串）。
         */
        public String resolveAppId(ChannelTypeEnum channelType) {
            if (channelType == null) {
                return "";
            }
            String raw = switch (channelType) {
                case FEISHU -> feishu != null ? feishu.getAppId() : null;
                case QQ_BOT -> qqBot != null ? qqBot.getAppId() : null;
                default -> null;
            };
            return raw != null ? raw.trim() : "";
        }

        /**
         * 返回去除尾部斜杠后的公网基础地址。
         */
        public String resolvePublicBaseUrl() {
            if (!StringUtils.hasText(publicBaseUrl)) {
                return "https://www.epsilon.beauty";
            }
            String trimmed = publicBaseUrl.trim();
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        }

        /**
         * 飞书机器人长连接与 OpenAPI 配置。
         */
        @Data
        public static class Feishu {
            private boolean enabled = false;
            private String appId = "";
            private String appSecret = "";
            private String apiBaseUrl = "https://open.feishu.cn/open-apis";

            public boolean isConfigured() {
                return enabled && StringUtils.hasText(appId) && StringUtils.hasText(appSecret);
            }
        }

        /**
         * QQ 开放平台机器人 WebSocket Gateway 与 OpenAPI v2 配置。
         */
        @Data
        public static class QqBot {
            private boolean enabled = false;
            private String appId = "";
            private String clientSecret = "";
            private String tokenUrl = "https://bots.qq.com/app/getAppAccessToken";
            private String apiBaseUrl = "https://api.sgroup.qq.com";
            private boolean sandbox = false;

            public boolean isConfigured() {
                return enabled && StringUtils.hasText(appId) && StringUtils.hasText(clientSecret);
            }
        }

        /**
         * IM SuperAgent Slow Path 轻量意图路由配置。
         */
        @Data
        public static class Router {
            private boolean enabled = true;
            private String modelSlot = "router";
            private int timeoutSeconds = 5;
        }
    }
}
