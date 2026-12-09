package com.travel.security;

/**
 * 通过 JWT 解析出的当前登录用户，作为 Controller 方法参数注入。
 */
public record LoginUser(Long id, String username, String role) {
}
