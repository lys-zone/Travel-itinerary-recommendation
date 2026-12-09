package com.travel.auth.controller;

import com.travel.auth.dto.AuthResponse;
import com.travel.auth.dto.LoginRequest;
import com.travel.auth.dto.RegisterRequest;
import com.travel.auth.service.AuthService;
import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.user.dto.UserProfileVO;
import com.travel.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "账号")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final UserService userService;

    @Operation(summary = "注册（注册成功直接返回 token）")
    @PostMapping("/register")
    public Result<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        return Result.ok(authService.register(request));
    }

    @Operation(summary = "登录")
    @PostMapping("/login")
    public Result<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return Result.ok(authService.login(request));
    }

    @Operation(summary = "退出登录（使当前 token 立即失效）")
    @PostMapping("/logout")
    public Result<Void> logout(@AuthenticationPrincipal LoginUser user) {
        authService.logout(user.id());
        return Result.ok(null);
    }

    @Operation(summary = "当前登录用户与画像")
    @GetMapping("/me")
    public Result<UserProfileVO> me(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(userService.getProfile(user.id()));
    }
}
