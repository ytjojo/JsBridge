package com.github.lzyzsd.jsbridge

import android.util.Log
import android.webkit.JavascriptInterface
import com.github.lzyzsd.jsbridge.core.BridgeCore

class AndroidJavascriptInterface(
    private val webViewJavascriptBridge: WebViewJavascriptBridge,
) {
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

    @JavascriptInterface
    fun isDebug(): String {
        return BridgeCore.isDebug.toString()
    }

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
