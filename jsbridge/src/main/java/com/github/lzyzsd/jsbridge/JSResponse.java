package com.github.lzyzsd.jsbridge;

/**
 * Native → JS 的响应消息体（对应 JS 发起的请求，经 {@code _dispatchMessage} 回传）。
 */
public class JSResponse {

    /** 对应 JS 请求中携带的 {@code callbackId}。 */
    public String responseId;

    /** 成功时的响应负载（当 {@link #error} 非空时为 null）。 */
    public String responseData;

    /** 所属页面代次号（{@code pageGeneration}）。 */
    public String pageId;

    /** 失败时的结构化错误对象；成功时为 null。 */
    public BridgeError error;

}
