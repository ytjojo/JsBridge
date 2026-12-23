package com.github.lzyzsd.jsbridge

import android.util.Log
import android.webkit.JavascriptInterface
import com.github.lzyzsd.jsbridge.core.BridgeCore

/**
 * 注入到 WebView 的 {@code window.AndroidBridge} 原生桥接对象，承担 JS → Native 的入口网关职责。
 *
 * <h3>线程与安全约束</h3>
 * <ul>
 *   <li>所有 {@link JavascriptInterface} 方法均在 WebView 内部的 {@code JavaBridge} 后台线程执行。</li>
 *   <li>参数声明为可空 {@code String?}，防止页面传入 {@code null}/{@code undefined} 在 Kotlin 非空断言处抛出 NPE。</li>
 *   <li>在后台线程和切回主线程后各做一次 {@link #canDispatch} 校验（双重检查），避免线程切换期间页面已跳转或销毁导致越权派发。</li>
 * </ul>
 */
class AndroidJavascriptInterface(
    private val webViewJavascriptBridge: WebViewJavascriptBridge,
) {
    /** 接收 JS 发起的请求 JSON，经来源校验后切回主线程交由 [WebViewJavascriptBridge.callFromWeb] 处理。 */
    @JavascriptInterface
    fun callFromWeb(data: String?) {
        if (BridgeCore.isDebug) {
            Log.d(TAG, "callFromWeb dataPresent=${data != null}")
        }
        if (data == null || !canDispatch("callFromWeb")) {
            return
        }
        BridgeCore.runOnUiThread {
            if (canDispatch("callFromWeb")) {
                webViewJavascriptBridge.callFromWeb(data)
            }
        }
    }

    /** 接收 JS 回传的响应 JSON，经来源校验后切回主线程交由 [WebViewJavascriptBridge.onResponseFromWeb] 处理。 */
    @JavascriptInterface
    fun onResponseFromWeb(data: String?) {
        if (BridgeCore.isDebug) {
            Log.d(TAG, "onResponseFromWeb dataPresent=${data != null}")
        }
        if (data == null || !canDispatch("onResponseFromWeb")) {
            return
        }
        BridgeCore.runOnUiThread {
            if (canDispatch("onResponseFromWeb")) {
                webViewJavascriptBridge.onResponseFromWeb(data)
            }
        }
    }

    /** 向 JS 暴露当前是否处于调试模式（返回字符串 "true"/"false" 以保持历史协议兼容）。 */
    @JavascriptInterface
    fun isDebug(): String {
        return BridgeCore.isDebug.toString()
    }

    /** 校验桥接是否未销毁且当前页面来源被白名单允许。 */
    private fun canDispatch(methodName: String): Boolean {
        if (webViewJavascriptBridge.isDestory) {
            return false
        }
        if (!webViewJavascriptBridge.isBridgeAllowed) {
            Log.w(TAG, "handlerName=<unknown> code=ORIGIN_NOT_ALLOWED method=$methodName")
            return false
        }
        return true
    }

    companion object {
        private const val TAG = "AndroidJsInterface"
    }
}
