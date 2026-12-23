package com.github.lzyzsd.jsbridge;

/**
 * Native → JS 的请求消息体（序列化为 JSON 后经 {@code _dispatchMessage} 投递）。
 */
public class JSRequest {

    /** 唯一回调 ID；为 null 表示单向调用，无需 JS 回包。 */
    public String callbackId;

    /** 请求负载（原始字符串或对象序列化后的 JSON 字符串）。 */
    public String data;

    /** 目标 JS 处理器名称；为 null 时由 JS 侧路由到 {@code defaultHandler}。 */
    public String handlerName;

    /** 所属页面代次号（{@code pageGeneration}），用于校验启动队列请求是否过期。 */
    public String pageId;
}
