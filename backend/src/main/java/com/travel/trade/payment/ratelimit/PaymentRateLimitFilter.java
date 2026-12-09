package com.travel.trade.payment.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.ErrorCode;
import com.travel.config.PaymentProperties;
import com.travel.security.LoginUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * 支付链路限流：下单、发起支付按「用户 + IP」，渠道回调按 IP。
 * <p>
 * Redis 固定分钟窗口计数；Redis 异常时放行（fail-open），避免限流组件故障阻断支付。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentRateLimitFilter extends OncePerRequestFilter {

    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    private static final String PAY_PATH = "/api/orders/*/pay";
    private static final String CALLBACK_PATH = "/api/payments/callback/*";

    private final StringRedisTemplate redisTemplate;
    private final PaymentProperties paymentProperties;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }
        String path = request.getRequestURI();
        String action;
        if ("/api/orders".equals(path)) {
            action = "order";
        } else if (MATCHER.match(PAY_PATH, path)) {
            action = "pay";
        } else if (MATCHER.match(CALLBACK_PATH, path)) {
            action = "callback";
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = currentUserId();
        String ip = clientIp(request);
        if (exceeded(action, userId, ip)) {
            writeTooManyRequests(response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean exceeded(String action, Long userId, String ip) {
        PaymentProperties.RateLimit limit = paymentProperties.getRateLimit();
        int userLimit = 0;
        int ipLimit;
        switch (action) {
            case "order" -> {
                userLimit = limit.getOrderPerMinute();
                ipLimit = limit.getOrderIpPerMinute();
            }
            case "pay" -> {
                userLimit = limit.getPayPerMinute();
                ipLimit = limit.getPayIpPerMinute();
            }
            default -> ipLimit = limit.getCallbackIpPerMinute();
        }
        try {
            if (userId != null && userLimit > 0
                    && increment("rate:payment:" + action + ":user:" + userId) > userLimit) {
                return true;
            }
            return increment("rate:payment:" + action + ":ip:" + ip) > ipLimit;
        } catch (Exception e) {
            log.warn("支付限流检查失败，已放行：{}", e.getMessage());
            return false;
        }
    }

    private long increment(String key) {
        String bucket = key + ":" + (System.currentTimeMillis() / 60_000);
        Long value = redisTemplate.opsForValue().increment(bucket);
        if (value != null && value == 1L) {
            redisTemplate.expire(bucket, Duration.ofSeconds(70));
        }
        return value == null ? 0 : value;
    }

    private Long currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof LoginUser user) {
            return user.id();
        }
        return null;
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private void writeTooManyRequests(HttpServletResponse response) throws IOException {
        ErrorCode errorCode = ErrorCode.TOO_MANY_REQUESTS;
        response.setStatus(errorCode.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(java.util.Map.of(
                "code", errorCode.getCode(),
                "message", errorCode.getMessage(),
                "data", "",
                "timestamp", System.currentTimeMillis())));
    }
}
