package com.mcc.webagent.auth.impl;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.auth.JwtService;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.constant.RedisKeyConsts;
import com.mcc.webagent.config.WebAgentProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 基于 JJWT HS256 与 Redis 活跃会话存储的 {@link JwtService} 默认实现类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
public class JwtServiceImpl implements JwtService {

    private static final Logger logger = LoggerFactory.getLogger(JwtServiceImpl.class);

    /**
     * JWT 载荷中存放用户名的自定义声明键。
     */
    private static final String CLAIM_USERNAME = "username";

    /**
     * HS256 签名密钥最小字节长度（256 bit）。
     */
    private static final int MIN_HMAC_KEY_BYTES = 32;

    /**
     * 开发环境未配置密钥时的兜底签名密钥。
     */
    private static final String FALLBACK_DEV_SECRET = "web-agent-dev-only-jwt-fallback-secret-change-in-prod-2026";

    private final WebAgentProperties.Jwt jwtProps;
    private final StringRedisTemplate redisTemplate;
    private volatile SecretKey secretKey;

    @Autowired
    public JwtServiceImpl(WebAgentProperties properties, ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this(properties.getJwt(), redisTemplateProvider.getIfAvailable());
    }

    public JwtServiceImpl(WebAgentProperties.Jwt jwtProps, StringRedisTemplate redisTemplate) {
        this.jwtProps = jwtProps;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 在 Bean 初始化阶段派生 HMAC 签名密钥，避免在构造方法中执行逻辑运算。
     */
    @PostConstruct
    public void init() {
        this.secretKey = deriveKey(jwtProps.getSecret());
    }

    @Override
    public IssuedToken issueToken(Long userId, String username) {
        String jti = UUID.randomUUID().toString();
        long ttl = jwtProps.getTtlSeconds() > 0 ? jwtProps.getTtlSeconds() : ChatConsts.DEFAULT_JWT_TTL_SECONDS;
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttl);

        String jwt = Jwts.builder()
                .id(jti)
                .subject(String.valueOf(userId))
                .claim(CLAIM_USERNAME, username)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(getOrInitSecretKey(), Jwts.SIG.HS256)
                .compact();

        storeSession(jti, userId, ttl);
        return new IssuedToken(jwt, jti, ttl);
    }

    @Override
    public Optional<AuthenticatedUser> verifyAndLoadSession(String token) {
        Optional<AuthenticatedUser> parsed = parseToken(token);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        AuthenticatedUser user = parsed.get();
        if (!isSessionActive(user.jti(), user.id())) {
            return Optional.empty();
        }
        return Optional.of(user);
    }

    @Override
    public Optional<AuthenticatedUser> parseToken(String token) {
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
            String jti = claims.getId();
            String username = claims.get(CLAIM_USERNAME, String.class);
            if (sub == null || jti == null || jti.isBlank()) {
                return Optional.empty();
            }
            Long userId = Long.parseLong(sub);
            return Optional.of(new AuthenticatedUser(userId, username != null ? username : "", jti));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public void revokeSession(String jti) {
        if (jti == null || jti.isBlank() || redisTemplate == null) {
            return;
        }
        redisTemplate.delete(RedisKeyConsts.buildAuthSessionKey(jti));
    }

    @Override
    public void revokeUserSessions(Long userId) {
        if (userId == null || redisTemplate == null) {
            return;
        }
        String pattern = RedisKeyConsts.buildAuthSessionKey("*");
        Set<String> keys = redisTemplate.keys(pattern);
        if (keys == null || keys.isEmpty()) {
            return;
        }
        String expected = String.valueOf(userId);
        List<String> owned = new ArrayList<>(keys.size());
        for (String key : keys) {
            String storedUserId = redisTemplate.opsForValue().get(key);
            if (expected.equals(storedUserId)) {
                owned.add(key);
            }
        }
        if (!owned.isEmpty()) {
            redisTemplate.delete(owned);
        }
    }

    @Override
    public String getCookieName() {
        String name = jwtProps.getCookieName();
        return (name == null || name.isBlank()) ? HttpHeaderConsts.DEFAULT_AUTH_COOKIE_NAME : name;
    }

    @Override
    public ResponseCookie buildAuthCookie(String token, long ttlSeconds) {
        return ResponseCookie.from(getCookieName(), token)
                .httpOnly(true)
                .path(HttpHeaderConsts.COOKIE_ROOT_PATH)
                .sameSite(HttpHeaderConsts.SAME_SITE_LAX)
                .maxAge(ttlSeconds)
                .build();
    }

    @Override
    public ResponseCookie buildClearCookie() {
        return ResponseCookie.from(getCookieName(), "")
                .httpOnly(true)
                .path(HttpHeaderConsts.COOKIE_ROOT_PATH)
                .sameSite(HttpHeaderConsts.SAME_SITE_LAX)
                .maxAge(0)
                .build();
    }

    /**
     * 将令牌 jti 与 userId 写入 Redis 会话键。
     */
    private void storeSession(String jti, Long userId, long ttlSeconds) {
        if (redisTemplate == null) {
            throw new IllegalStateException("Redis 不可用，无法写入认证会话");
        }
        redisTemplate.opsForValue().set(
                RedisKeyConsts.buildAuthSessionKey(jti),
                String.valueOf(userId),
                Duration.ofSeconds(ttlSeconds));
    }

    /**
     * 校验 Redis 中会话键是否存在且归属目标用户。
     */
    private boolean isSessionActive(String jti, Long expectedUserId) {
        if (jti == null || jti.isBlank() || expectedUserId == null || redisTemplate == null) {
            return false;
        }
        String storedUserId = redisTemplate.opsForValue().get(RedisKeyConsts.buildAuthSessionKey(jti));
        return String.valueOf(expectedUserId).equals(storedUserId);
    }

    private SecretKey getOrInitSecretKey() {
        SecretKey key = this.secretKey;
        if (key == null) {
            key = deriveKey(jwtProps.getSecret());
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
