package com.lingsql.rbac.security;

import com.lingsql.config.LingSqlProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Spring Security 配置。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String[] ADMIN_SPA_ROUTES = {
            "/",
            "/login",
            "/password-change",
            "/layout",
            "/chat",
            "/dashboard",
            "/model",
            "/tenant",
            "/plan",
            "/digital-employee",
            "/billing",
            "/datasource",
            "/lexicon",
            "/join-rule",
            "/metadata",
            "/experience",
            "/user",
            "/role",
            "/permission",
            "/audit",
            "/sql-log",
            // 2026-10-27 补齐：以下路由前端已实现但未放行，直接访问或刷新会返回 401 JSON，
            // 表现为"点了能进、刷新就崩"。清单已与 web_src/src/router/index.ts 对齐。
            "/approval",
            "/chat-history",
            "/chat/history",
            "/history",
            "/memory",
            "/memory-admin",
            "/menu",
            "/organization",
            "/plugin",
            "/knowledge"
    };

    private final TokenAuthenticationFilter tokenAuthenticationFilter;
    private final PasswordChangeOnlyAuthorizationFilter passwordChangeOnlyAuthorizationFilter;
    private final LingSqlProperties properties;
    private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
    private final RestAccessDeniedHandler restAccessDeniedHandler;

    /**
     * 安全过滤链配置。
     *
     * @param http HttpSecurity
     * @return 过滤链
     * @throws Exception 异常
     * @author 余炘洋
     * @date 2026-01-23
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // 关闭 CSRF 属于有意设计：本服务是无状态 REST API，主凭证为 Authorization Bearer Token，
        // 会话不存于服务端（SessionCreationPolicy.STATELESS），不存在浏览器自动携带的会话凭证可供滥用。
        // 唯一使用 Cookie 的场景是 Refresh Token，由 RefreshTokenCookieManager 强制
        // HttpOnly + SameSite=Lax + 限定 Path=/api/v1/auth，跨站表单提交无法携带。
        http.csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/refresh").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.GET, ADMIN_SPA_ROUTES).permitAll()
                        .requestMatchers("/error", "/favicon.ico", "/admin/**", "/assets/**", "/static/**").permitAll()
                        .anyRequest().authenticated())
                .httpBasic(AbstractHttpConfigurer::disable)
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(restAuthenticationEntryPoint)
                        .accessDeniedHandler(restAccessDeniedHandler));

        http.addFilterBefore(tokenAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        http.addFilterAfter(passwordChangeOnlyAuthorizationFilter, TokenAuthenticationFilter.class);
        return http.build();
    }

    /**
     * CORS 配置源。
     *
     * @return CORS 配置源
     * @author 余炘洋
     * @date 2026-01-23
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        LingSqlProperties.Cors cors = properties.getCors();
        if (cors == null || !cors.isEnabled()) {
            return source;
        }
        List<String> allowedOrigins = cors.getAllowedOrigins();
        if (allowedOrigins == null || allowedOrigins.isEmpty()) {
            return source;
        }
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowCredentials(cors.isAllowCredentials());
        configuration.setAllowedMethods(cors.getAllowedMethods());
        configuration.setAllowedHeaders(cors.getAllowedHeaders());
        configuration.setExposedHeaders(cors.getExposedHeaders());
        configuration.setMaxAge(cors.getMaxAge());
        if (allowedOrigins.contains("*")) {
            configuration.setAllowedOriginPatterns(List.of("*"));
        } else {
            configuration.setAllowedOrigins(allowedOrigins);
        }
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    /**
     * 密码编码器。
     *
     * @return 密码编码器
     * @author 余炘洋
     * @date 2026-01-23
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

}
