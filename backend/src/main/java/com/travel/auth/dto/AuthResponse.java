package com.travel.auth.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class AuthResponse {

    private String token;

    /** 有效期（秒），供前端计算刷新时机 */
    private long expiresIn;

    private UserVO user;
}
