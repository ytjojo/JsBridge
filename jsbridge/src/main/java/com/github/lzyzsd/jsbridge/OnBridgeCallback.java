package com.github.lzyzsd.jsbridge;

/**
 * 跨端调用的结果回调接口（双向通用）。
 *
 * <p>默认提供空实现的 {@link #onError(BridgeError)} 以兼容仅覆写 {@link #onCallBack(String)}
 * 的旧版调用方，避免将桥接错误混入成功回调通道。</p>
 */
public interface OnBridgeCallback {

    /**
     * 成功收到对端响应时触发（在主线程回调）。
     *
     * @param data 响应数据；对象/数组通常以 JSON 字符串形式传入
     */
    void onCallBack(String data);

    /**
     * 调用因来源拦截、页面跳转、WebView 销毁、对端异常等原因失败时触发。
     *
     * @param error 结构化错误对象，保证 {@code code} 与 {@code message} 非空
     */
    default void onError(BridgeError error) {
    }

}
