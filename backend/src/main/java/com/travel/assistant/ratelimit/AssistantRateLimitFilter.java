package com.travel.assistant.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** 匿名解析按 IP 限流，Redis 异常时放行，不阻断规则兜底 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantRateLimitFilter extends OncePerRequestFilter {

    private static final String PARSE_PATH = "/api/assistant/parse";
    private static final int LIMIT_PER_MINUTE = 20;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod()) || !PARSE_PATH.equals(request.getRequestURI())) {
            filterChain.doFilter(request, response);
            return;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank() ? forwarded.split(",")[0].trim() : request.getRemoteAddr();
        try {
            String key = "rate:assistant:parse:ip:" + ip + ":" + System.currentTimeMillis() / 60_000;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1L) redisTemplate.expire(key, Duration.ofSeconds(70));
            if (count != null && count > LIMIT_PER_MINUTE) {
                writeTooManyRequests(response);
                return;
            }
        } catch (Exception e) {
            log.warn("智能助手限流检查失败，已放行：{}", e.getMessage());
        }
        filterChain.doFilter(request, response);
    }

    private void writeTooManyRequests(HttpServletResponse response) throws IOException {
        ErrorCode errorCode = ErrorCode.ASSISTANT_RATE_LIMITED;
        response.setStatus(errorCode.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(Map.of(
                "code", errorCode.getCode(), "message", errorCode.getMessage(), "data", "",
                "timestamp", System.currentTimeMillis())));
    }
}
