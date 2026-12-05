package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.config.WebAgentProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * 纯无状态 JWT 令牌签发、验签解析与认证 Cookie 构造工具组件（不依赖 Redis）。
 * 使用 JJWT HS256 算法签发令牌，并在启动时派生不少于 256-bit 的签名密钥。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Component
@RequiredArgsConstructor
public class JwtUtils {

    private static final Logger logger = LoggerFactory.getLogger(JwtUtils.class);

    /**
     * HS256 签名密钥最小字节长度（256 bit）。
     */
    private static final int MIN_HMAC_KEY_BYTES = 32;

    /**
     * 开发环境未配置密钥时的兜底签名密钥。
     */
    private static final String FALLBACK_DEV_SECRET = "web-agent-dev-only-jwt-fallback-secret-change-in-prod-2026";

    private final WebAgentProperties properties;
    private volatile SecretKey secretKey;

    /**
     * 在 Bean 初始化阶段派生 HMAC-SHA256 签名密钥。
     */
    @PostConstruct
    public void init() {
        this.secretKey = deriveKey(jwtProps().getSecret());
    }

    /**
     * 签发带 HS256 签名的无状态 JWT 令牌（仅包含标准 {@code sub}、{@code jti}、{@code iat}、{@code exp}）。
     *
     * @param userId 用户主键 ID
     * @return 签名后的 JWT 字符串
     */
    public String generateToken(Long userId) {
        String jti = UUID.randomUUID().toString();
        long ttl = getTtlSeconds();
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttl);

        return Jwts.builder()
                .id(jti)
                .subject(String.valueOf(userId))
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(getOrInitSecretKey(), Jwts.SIG.HS256)
                .compact();
    }

    /**
     * 验签并校验有效期后提取用户主键 ID；令牌缺失、签名非法或已过期时返回空。
     *
     * @param token 原始 JWT 字符串
     * @return 解析出的正整数用户 ID，非法时返回 {@link Optional#empty()}
     */
    public Optional<Long> parseUserId(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getOrInitSecretKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String sub = claims.getSubject();
            if (sub == null || sub.isBlank()) {
                return Optional.empty();
            }
            long userId = Long.parseLong(sub);
            return userId > 0L ? Optional.of(userId) : Optional.empty();
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * 获取当前配置的 JWT 有效时长（秒）。
     *
     * @return 有效时长（秒）
     */
    public long getTtlSeconds() {
        long ttl = jwtProps().getTtlSeconds();
        return ttl > 0L ? ttl : ChatConstant.DEFAULT_JWT_TTL_SECONDS;
    }

    /**
     * 获取当前配置的认证 Cookie 名称。
     *
     * @return Cookie 名称
     */
    public String getCookieName() {
        String name = jwtProps().getCookieName();
        return (name == null || name.isBlank()) ? HttpHeaderConstant.DEFAULT_AUTH_COOKIE_NAME : name;
    }

    /**
     * 解析当前生效的原始签名密钥字符串（未配置 {@code webagent.jwt.secret} 时回退开发环境兜底密钥），
     * 供同源内部工具（如产物公开下载 HMAC 签名）进行密码学域分离派生子密钥。
     *
     * @return 非空原始密钥字符串
     */
    public String getEffectiveSecretRaw() {
        String raw = jwtProps().getSecret();
        if (raw == null || raw.isBlank()) {
            return FALLBACK_DEV_SECRET;
        }
        return raw;
    }

    /**
     * 构造登录/注册成功后下发的 {@code Set-Cookie} 响应头对象。
     *
     * @param token JWT 字符串
     * @return HttpOnly + SameSite=Lax Cookie 对象
     */
    public ResponseCookie buildAuthCookie(String token) {
        return ResponseCookie.from(getCookieName(), token)
                .httpOnly(true)
                .path(HttpHeaderConstant.COOKIE_ROOT_PATH)
                .sameSite(HttpHeaderConstant.SAME_SITE_LAX)
                .maxAge(getTtlSeconds())
                .build();
    }

    /**
     * 构造登出时用于清除认证 Cookie 的立即失效 {@code Set-Cookie} 对象。
     *
     * @return 立即失效的 Cookie 对象
     */
    public ResponseCookie buildClearCookie() {
        return ResponseCookie.from(getCookieName(), "")
                .httpOnly(true)
                .path(HttpHeaderConstant.COOKIE_ROOT_PATH)
                .sameSite(HttpHeaderConstant.SAME_SITE_LAX)
                .maxAge(0)
                .build();
    }

    /**
     * 按 {@code Authorization: Bearer <token>} 优先、认证 Cookie 兜底的顺序提取请求令牌。
     *
     * @param request HTTP 请求对象
     * @return 提取出的令牌字符串，不存在时返回 {@code null}
     */
    public String extractToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        int prefixLen = HttpHeaderConstant.BEARER_PREFIX.length();
        if (authHeader != null
                && authHeader.regionMatches(true, 0, HttpHeaderConstant.BEARER_PREFIX, 0, prefixLen)) {
            String bearerToken = authHeader.substring(prefixLen).trim();
            if (!bearerToken.isEmpty()) {
                return bearerToken;
            }
        }
        return extractCookieToken(request);
    }

    /**
     * 从 HTTP 请求的 Cookie 数组中提取认证令牌。
     *
     * @param request HTTP 请求对象
     * @return 去除首尾空白后的令牌字符串，不存在时返回 {@code null}
     */
    public String extractCookieToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        String cookieName = getCookieName();
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank()) {
                    return value.trim();
                }
            }
        }
        return null;
    }

    private WebAgentProperties.Jwt jwtProps() {
        return properties.getJwt();
    }

    private SecretKey getOrInitSecretKey() {
        SecretKey key = this.secretKey;
        if (key == null) {
            key = deriveKey(jwtProps().getSecret());
            this.secretKey = key;
        }
        return key;
    }

    /**
     * 派生不少于 32 字节的 HMAC-SHA256 签名密钥。
     */
    private static SecretKey deriveKey(String configuredSecret) {
        String raw = configuredSecret;
        if (raw == null || raw.isBlank()) {
            logger.warn("未配置 webagent.jwt.secret，当前使用开发环境默认兜底密钥");
            raw = FALLBACK_DEV_SECRET;
        }
        byte[] keyBytes = raw.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_HMAC_KEY_BYTES) {
            try {
                keyBytes = MessageDigest.getInstance("SHA-256").digest(keyBytes);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("当前 JDK 不支持 SHA-256 算法", e);
            }
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
