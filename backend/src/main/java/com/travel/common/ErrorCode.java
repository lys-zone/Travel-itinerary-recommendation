package com.travel.common;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 业务错误码。
 * <p>
 * 分层约定：
 * <ul>
 *   <li>10xxx 通用（参数、格式、资源、冲突）</li>
 *   <li>11xxx 账号与鉴权</li>
 *   <li>12xxx POI 与检索</li>
 *   <li>13xxx 行程规划</li>
 *   <li>14xxx 社区</li>
 *   <li>15xxx 系统</li>
 *   <li>16xxx 支付</li>
 *   <li>17xxx 智能助手</li>
 * </ul>
 * HTTP 状态码由 {@link #status} 决定，业务码由 {@link #code} 表达具体原因，
 * 两者分离，前端可同时按 HTTP 状态做兜底、按业务码做精确提示。
 */
@Getter
public enum ErrorCode {

    // ---------- 通用 10xxx ----------
    INVALID_PARAM(10001, "参数校验失败", HttpStatus.BAD_REQUEST),
    MISSING_PARAM(10002, "缺少参数", HttpStatus.BAD_REQUEST),
    TYPE_MISMATCH(10003, "参数格式错误", HttpStatus.BAD_REQUEST),
    MALFORMED_BODY(10004, "请求体格式错误", HttpStatus.BAD_REQUEST),
    RESOURCE_NOT_FOUND(10005, "请求的资源不存在", HttpStatus.NOT_FOUND),
    DUPLICATE_DATA(10006, "数据已存在，请勿重复提交", HttpStatus.CONFLICT),
    METHOD_NOT_ALLOWED(10007, "请求方法不支持", HttpStatus.METHOD_NOT_ALLOWED),
    UNSUPPORTED_MEDIA_TYPE(10008, "请求内容类型不支持", HttpStatus.UNSUPPORTED_MEDIA_TYPE),

    // ---------- 账号与鉴权 11xxx ----------
    UNAUTHORIZED(11001, "未登录或登录已过期", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(11002, "无权访问", HttpStatus.FORBIDDEN),
    RATE_LIMITED(11003, "操作过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),
    USERNAME_EXISTS(11101, "用户名已被注册", HttpStatus.CONFLICT),
    LOGIN_FAILED(11102, "用户名或密码错误", HttpStatus.UNAUTHORIZED),
    USER_DISABLED(11103, "账号已被禁用", HttpStatus.FORBIDDEN),
    USER_NOT_FOUND(11104, "用户不存在", HttpStatus.NOT_FOUND),

    // ---------- POI 与检索 12xxx ----------
    POI_NOT_FOUND(12101, "POI 不存在或已下架", HttpStatus.NOT_FOUND),
    GEOCODE_UNAVAILABLE(12002, "地址解析服务暂不可用", HttpStatus.SERVICE_UNAVAILABLE),

    // ---------- 行程规划 13xxx ----------
    ITINERARY_ALGO_UNAVAILABLE(13001, "行程规划服务暂不可用，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE),
    ITINERARY_GENERATE_FAILED(13002, "行程生成失败：缺少可用景点数据", HttpStatus.UNPROCESSABLE_ENTITY),
    ITINERARY_NOT_FOUND(13003, "行程不存在", HttpStatus.NOT_FOUND),
    GUIDE_LOCKED(13009, "深度攻略未解锁，请先购买解锁权益", HttpStatus.FORBIDDEN),

    // ---------- 社区 14xxx ----------
    POST_NOT_FOUND(14101, "帖子不存在或已删除", HttpStatus.NOT_FOUND),
    COMMENT_NOT_FOUND(14102, "评论不存在或已删除", HttpStatus.NOT_FOUND),
    POST_FORBIDDEN(14103, "只能操作自己的帖子", HttpStatus.FORBIDDEN),
    COMMENT_FORBIDDEN(14104, "无权删除该评论", HttpStatus.FORBIDDEN),
    IMAGE_TYPE_NOT_ALLOWED(14105, "仅支持 jpg/jpeg/png/webp 格式", HttpStatus.BAD_REQUEST),
    IMAGE_TOO_LARGE(14106, "图片大小超出限制", HttpStatus.BAD_REQUEST),
    IMAGE_UPLOAD_FAILED(14107, "图片上传失败，请重试", HttpStatus.INTERNAL_SERVER_ERROR),
    CONTENT_INVALID(14108, "内容不符合要求", HttpStatus.BAD_REQUEST),

    // ---------- 系统 15xxx ----------
    SERVER_ERROR(15000, "服务内部错误", HttpStatus.INTERNAL_SERVER_ERROR),

    // ---------- 支付 16xxx ----------
    PRODUCT_NOT_FOUND(16101, "商品不存在", HttpStatus.NOT_FOUND),
    PRODUCT_OFF_SHELF(16102, "商品已下架", HttpStatus.CONFLICT),
    SKU_NOT_FOUND(16103, "商品规格不存在", HttpStatus.NOT_FOUND),
    OUT_OF_STOCK(16104, "库存不足", HttpStatus.CONFLICT),
    ORDER_NOT_FOUND(16105, "订单不存在", HttpStatus.NOT_FOUND),
    ORDER_STATUS_INVALID(16106, "当前订单状态不允许该操作", HttpStatus.CONFLICT),
    ORDER_EXPIRED(16107, "订单已超时", HttpStatus.GONE),
    PAYMENT_NOT_FOUND(16108, "支付单不存在", HttpStatus.NOT_FOUND),
    PAYMENT_FAILED(16109, "支付失败", HttpStatus.CONFLICT),
    CALLBACK_SIGNATURE_INVALID(16110, "回调验签失败", HttpStatus.BAD_REQUEST),
    REFUND_NOT_ALLOWED(16111, "当前状态不允许退款", HttpStatus.CONFLICT),
    REFUND_AMOUNT_INVALID(16112, "退款金额非法", HttpStatus.BAD_REQUEST),
    DUPLICATE_REQUEST(16113, "重复请求", HttpStatus.CONFLICT),
    PAYMENT_CHANNEL_UNAVAILABLE(16114, "支付渠道不可用", HttpStatus.SERVICE_UNAVAILABLE),
    TICKET_NOT_FOUND(16115, "核销码不存在", HttpStatus.NOT_FOUND),
    TICKET_ALREADY_USED(16116, "核销码已使用", HttpStatus.CONFLICT),
    REFUND_NOT_FOUND(16117, "退款单不存在", HttpStatus.NOT_FOUND),
    TOO_MANY_REQUESTS(16118, "请求过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),

    // ---------- 智能助手 17xxx ----------
    ASSISTANT_INPUT_INVALID(17001, "请输入 1~500 字的旅行需求", HttpStatus.BAD_REQUEST),
    ASSISTANT_PARSE_FAILED(17002, "暂时无法理解这段需求，请换一种说法", HttpStatus.UNPROCESSABLE_ENTITY),
    ASSISTANT_RATE_LIMITED(17003, "请求过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),
    ASSISTANT_EXPLAIN_FAILED(17004, "行程讲解生成失败，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);

    private final int code;
    private final String message;
    private final HttpStatus status;

    ErrorCode(int code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }
}
