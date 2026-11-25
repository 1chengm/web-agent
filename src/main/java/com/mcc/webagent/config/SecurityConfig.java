package com.mcc.webagent.config;

import com.mcc.webagent.auth.JwtAuthenticationFilter;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 无状态 Spring Security 安全配置类，集成 JWT / Cookie 统一鉴权过滤器。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
public class SecurityConfig {

    /**
     * 注册 BCrypt 密码加密器。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 构建 HTTP 安全过滤链。
     *
     * @param http       Spring Security HTTP 配置器
     * @param jwtFilter  JWT 鉴权过滤器
     * @param properties 应用配置属性
     * @return 安全过滤链
     * @throws Exception 配置构建异常
     */
    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationFilter jwtFilter,
            WebAgentProperties properties) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                writeErrorJson(response, ErrorCodeEnum.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeErrorJson(response, ErrorCodeEnum.FORBIDDEN)))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(
                            "/api/auth/register",
                            "/api/auth/login",
                            "/api/auth/logout",
                            "/internal/site-authz",
                            "/error").permitAll();
                    // 已上传文件公开只读（对象键含随机 UUID，不可枚举）
                    auth.requestMatchers(HttpMethod.GET, "/api/files/view/**").permitAll();
                    // 开发模式下允许本机直接访问静态托管站点路径（线上由 Nginx 承接）
                    if (properties.getSite().isDevStaticServing()) {
                        auth.requestMatchers("/sites/**", "/sites-preview/**").permitAll();
                    }
                    auth.anyRequest().authenticated();
                })
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    /**
     * 向响应体输出统一 JSON 错误结构。
     */
    private static void writeErrorJson(HttpServletResponse response, ErrorCodeEnum errorCode) throws IOException {
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(
                "{\"code\":\"" + errorCode.getCode() + "\",\"message\":\"" + errorCode.getDefaultMessage() + "\"}");
    }
}
