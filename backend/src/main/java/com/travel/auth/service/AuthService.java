package com.travel.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.auth.dto.AuthResponse;
import com.travel.auth.dto.LoginRequest;
import com.travel.auth.dto.RegisterRequest;
import com.travel.auth.dto.UserVO;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.security.JwtAuthFilter;
import com.travel.security.JwtService;
import com.travel.user.entity.User;
import com.travel.user.entity.UserProfile;
import com.travel.user.mapper.UserMapper;
import com.travel.user.mapper.UserProfileMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    /** 登录失败计数：5 次失败锁定 10 分钟，防止口令暴力破解 */
    private static final String LOGIN_FAIL_PREFIX = "auth:login:fail:";
    private static final int MAX_LOGIN_FAILS = 5;
    private static final Duration LOGIN_LOCK_DURATION = Duration.ofMinutes(10);

    private final UserMapper userMapper;
    private final UserProfileMapper userProfileMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final StringRedisTemplate redisTemplate;

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, request.getUsername()));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.USERNAME_EXISTS);
        }

        User user = new User();
        user.setUsername(request.getUsername());
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        user.setNickname(StringUtils.hasText(request.getNickname())
                ? request.getNickname() : request.getUsername());
        user.setRole("USER");
        user.setStatus(1);
        userMapper.insert(user);

        // 注册即建立默认画像，保证后续推荐始终有可用的画像行
        UserProfile profile = new UserProfile();
        profile.setUserId(user.getId());
        profile.setPace("moderate");
        profile.setBudgetLevel("medium");
        profile.setCompanion("solo");
        profile.setPreferredDays(2);
        userProfileMapper.insert(profile);

        redisTemplate.delete(LOGIN_FAIL_PREFIX + request.getUsername());
        return issueToken(user);
    }

    public AuthResponse login(LoginRequest request) {
        String failKey = LOGIN_FAIL_PREFIX + request.getUsername();
        String failCount = redisTemplate.opsForValue().get(failKey);
        if (failCount != null && Integer.parseInt(failCount) >= MAX_LOGIN_FAILS) {
            throw new BizException(ErrorCode.RATE_LIMITED, "登录失败次数过多，请 10 分钟后再试");
        }

        User user = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, request.getUsername()));
        if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            Long fails = redisTemplate.opsForValue().increment(failKey);
            if (fails != null && fails == 1) {
                redisTemplate.expire(failKey, LOGIN_LOCK_DURATION);
            }
            if (fails != null && fails >= MAX_LOGIN_FAILS) {
                log.warn("登录失败次数达到上限，已锁定 10 分钟：username={}", request.getUsername());
            }
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(ErrorCode.USER_DISABLED);
        }
        redisTemplate.delete(failKey);
        return issueToken(user);
    }

    /**
     * 退出登录：删除 Redis 中的登录态，使已签发的 JWT 立即失效。
     */
    public void logout(Long userId) {
        redisTemplate.delete(JwtAuthFilter.TOKEN_KEY_PREFIX + userId);
    }

    private AuthResponse issueToken(User user) {
        String token = jwtService.generate(user.getId(), user.getUsername(), user.getRole());
        redisTemplate.opsForValue().set(
                JwtAuthFilter.TOKEN_KEY_PREFIX + user.getId(),
                token,
                Duration.ofSeconds(jwtService.getExpireSeconds()));
        UserVO userVO = new UserVO(user.getId(), user.getUsername(),
                user.getNickname(), user.getAvatar(), user.getRole());
        return new AuthResponse(token, jwtService.getExpireSeconds(), userVO);
    }
}
