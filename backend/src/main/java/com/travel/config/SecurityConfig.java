package com.travel.config;

import com.travel.assistant.ratelimit.AssistantRateLimitFilter;
import com.travel.common.ErrorCode;
import com.travel.security.JwtAuthFilter;
import com.travel.trade.payment.ratelimit.PaymentRateLimitFilter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final PaymentRateLimitFilter paymentRateLimitFilter;
    private final AssistantRateLimitFilter assistantRateLimitFilter;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // SSE 讲解完成后 Tomcat 会再派发一次 ASYNC；JWT 过滤器不参与该派发，
                        // 这里放行内部的异步派发，首个 REQUEST 仍按下面的规则鉴权
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        // 用户态接口需登录，必须排在 /api/poi/** 放行之前（先匹配先生效）
                        .requestMatchers(HttpMethod.GET, "/api/poi/*/state").authenticated()
                        // 游客可浏览：POI 检索、城市数据、首页推荐（登录后自动个性化）、只读行程分享
                        .requestMatchers(HttpMethod.GET, "/api/poi/**", "/api/city/**", "/api/rec/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/share/**").permitAll()
                        // 社区帖子与图片公开浏览，发帖/编辑/删除仍需登录
                        .requestMatchers(HttpMethod.GET, "/api/community/posts/**").permitAll()
                        // 支付商品可公开浏览，管理端维护需要 ADMIN 角色
                        .requestMatchers(HttpMethod.GET, "/api/products/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        // 渠道异步回调由渠道服务器调用，不走登录态；验签在业务层完成
                        .requestMatchers(HttpMethod.POST, "/api/payments/callback/**").permitAll()
                        // 上传图片公开访问，nginx 与 Vite 都按 /uploads/ 前缀反代
                        .requestMatchers(HttpMethod.GET, "/uploads/**").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/auth/register", "/api/auth/login").permitAll()
                        // 游客可在首页体验意图解析，讲解接口仍需登录
                        .requestMatchers(HttpMethod.POST, "/api/assistant/parse").permitAll()
                        .requestMatchers("/actuator/health", "/error",
                                "/doc.html", "/webjars/**", "/v3/api-docs/**",
                                "/swagger-ui/**", "/swagger-resources/**", "/favicon.ico").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                writeJson(response, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, deniedException) ->
                                writeJson(response, ErrorCode.FORBIDDEN)))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(assistantRateLimitFilter, JwtAuthFilter.class)
                .addFilterAfter(paymentRateLimitFilter, JwtAuthFilter.class);
        return http.build();
    }

    private static void writeJson(HttpServletResponse response, ErrorCode errorCode) throws java.io.IOException {
        response.setStatus(errorCode.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(
                "{\"code\":" + errorCode.getCode() + ",\"message\":\""
                        + errorCode.getMessage() + "\",\"data\":null}");
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        // 前端开发服务器（Vite 默认 5173）
        config.setAllowedOriginPatterns(List.of("http://localhost:*", "http://127.0.0.1:*"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
