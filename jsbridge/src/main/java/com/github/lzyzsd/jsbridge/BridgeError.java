package com.github.lzyzsd.jsbridge;

import com.google.gson.Gson;

/**
 * 跨端桥接的结构化错误对象，用于 Native 与 JS 双向透传失败原因。
 *
 * <p>常见错误码包括：
 * {@code ORIGIN_NOT_ALLOWED}、{@code BRIDGE_DESTROYED}、{@code BRIDGE_INJECTION_FAILED}、
 * {@code PAGE_CLOSED}、{@code HANDLER_NOT_FOUND}、{@code HANDLER_EXCEPTION}、
 * {@code STALE_PAGE_REQUEST}、{@code STALE_PAGE_RESPONSE} 等。</p>
 */
public class BridgeError {
    /** 复用静态 Gson 实例，避免每次序列化重复创建。 */
    private static final Gson GSON = new Gson();

    /** 机器可读的稳定错误码（大写下划线风格）。 */
    public String code;
    /** 面向日志与排查的可读错误描述。 */
    public String message;
    /** 触发该错误的 handler 名称；若为默认通道或框架级错误可能为空。 */
    public String handlerName;

    public BridgeError() {
    }

    public BridgeError(String code, String message, String handlerName) {
        this.code = code;
        this.message = message;
        this.handlerName = handlerName;
    }

    /** 将错误对象序列化为 JSON 字符串，便于日志输出或跨端传递。 */
    public String toJson() {
        return GSON.toJson(this);
    }
}
