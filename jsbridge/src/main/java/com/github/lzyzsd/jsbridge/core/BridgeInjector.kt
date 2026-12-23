package com.github.lzyzsd.jsbridge.core

import android.graphics.Bitmap
import android.util.Log
import android.webkit.WebView
import com.github.lzyzsd.jsbridge.BridgeWebView
import com.github.lzyzsd.jsbridge.OnPageLoadListener
import com.github.lzyzsd.jsbridge.OnProgressChangedListener

/**
 * H5 侧桥接脚本（`android_bridge_script.js`）的生命周期注入器。
 *
 * <h3>核心机制</h3>
 * <ul>
 *   <li><b>双时机触发</b>：在 [onProgressChanged] 达到 [INJECTION_PROGRESS]（75%）时提前尝试注入，
 *       并在 [onPageFinished] 时兜底补注，确保业务脚本尽早收到 `WebViewJavascriptBridgeReady` 事件。</li>
 *   <li><b>幂等与并发防重</b>：通过 [isJSLoaded] 与 [injectionInFlight] 保证同一页面仅执行一次注入。</li>
 *   <li><b>代次隔离</b>：每次 [onPageStarted] 与 [onDestroy] 均递增 [generation]，
 *       避免上一页面的异步 `evaluateJavascript` 回调或超时任务误标记新页面就绪。</li>
 *   <li><b>超时兜底</b>：若脚本执行超过 [INJECTION_TIMEOUT_MS]（10 秒）仍无返回，
 *       主动通知 [MessageDispatcher.onBridgeInjectionFailed] 失败所有启动队列中的请求。</li>
 * </ul>
 */
class BridgeInjector(val bridgeWebview: BridgeWebView) : OnPageLoadListener,
    OnProgressChangedListener {

    /** 经 5/4 放大映射后的当前展示进度（0..100），用于向外部进度监听者平滑回调。 */
    var mProgress = 0
        private set

    /** 当前页面是否已完成桥接脚本注入并初始化成功。 */
    var isJSLoaded = false
        private set

    /** 当前页面是否已有一次注入正在异步执行中，防止进度多次回调触发重复注入。 */
    private var injectionInFlight = false

    /** 注入代次号：页面跳转或销毁时自增，用于丢弃过期异步回调与超时任务。 */
    private var generation = 0L

    /** 当前在途注入的超时检测任务引用，便于就绪、跳转或销毁时取消。 */
    private var injectionTimeout: Runnable? = null

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        val progress = Math.min(100, newProgress * 5 / 4)
        if (mProgress != progress) {
            mProgress = progress
            bridgeWebview.getFixProgressListeners().forEach {
                it.onProgressChanged(view, mProgress)
            }
            if (BridgeCore.isDebug) {
                Log.d(TAG, "onProgressChanged: $mProgress")
            }
        }
        // 进度达到阈值时提前注入，减少页面首屏等待桥接就绪的延迟
        if (newProgress >= INJECTION_PROGRESS) {
            injectJsBridge()
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        // 新页面开始加载：切换代次并重置全部注入态与待触发超时任务
        generation++
        mProgress = 0
        isJSLoaded = false
        injectionInFlight = false
        injectionTimeout?.let { BridgeCore.handler.removeCallbacks(it) }
        injectionTimeout = null
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        // 兜底注入：部分页面或本地资源可能跳过 75% 进度回调直接到达 onPageFinished
        if (!isJSLoaded) {
            injectJsBridge()
        }
    }

    /**
     * 在主线程执行桥接脚本注入。
     *
     * 注入前统一以 [MessageDispatcher.isBridgeAllowed] 为准校验来源权限，
     * 避免直接读取 `webView.url` 在重定向或早期进度回调中出现 URL 滞后。
     */
    private fun injectJsBridge() {
        BridgeCore.runOnUiThread {
            if (isJSLoaded || injectionInFlight ||
                !bridgeWebview.messageDispatcher.isBridgeAllowed()
            ) {
                return@runOnUiThread
            }
            val script = BridgeCore.getBridgeJavascript(bridgeWebview.context)
            if (script.isEmpty()) {
                bridgeWebview.messageDispatcher.onBridgeInjectionFailed("Unable to read the bridge JavaScript asset")
                return@runOnUiThread
            }

            val currentGeneration = generation
            injectionInFlight = true
            try {
                bridgeWebview.evaluateJavascript(script) { value ->
                    BridgeCore.runOnUiThread {
                        // 若等待期间页面已跳转或销毁，直接忽略旧代次的注入结果
                        if (currentGeneration != generation) {
                            return@runOnUiThread
                        }
                        clearInjectionTimeout()
                        injectionInFlight = false
                        // android_bridge_script.js IIFE 正常执行完毕后固定返回布尔值 true
                        if (value == "true") {
                            onWebViewJavascriptBridgeReady()
                        } else {
                            bridgeWebview.messageDispatcher.onBridgeInjectionFailed(
                                "Bridge JavaScript did not initialize successfully: $value"
                            )
                        }
                    }
                }
                val timeout = Runnable {
                    if (currentGeneration == generation && injectionInFlight) {
                        injectionInFlight = false
                        injectionTimeout = null
                        bridgeWebview.messageDispatcher.onBridgeInjectionFailed("Bridge JavaScript injection timed out")
                    }
                }
                injectionTimeout = timeout
                BridgeCore.handler.postDelayed(timeout, INJECTION_TIMEOUT_MS)
            } catch (exception: Exception) {
                clearInjectionTimeout()
                injectionInFlight = false
                Log.e(TAG, "handlerName=<injection> code=JAVASCRIPT_INJECTION_FAILED", exception)
                bridgeWebview.messageDispatcher.onBridgeInjectionFailed(exception.message ?: "Injection failed")
            }
        }
    }

    /** 标记当前页桥接已就绪，并通知 [MessageDispatcher] 冲刷启动期间排队的请求。 */
    fun onWebViewJavascriptBridgeReady() {
        isJSLoaded = true
        injectionFailedReset()
        bridgeWebview.messageDispatcher.onWebViewJavascriptBridgeReady()
    }

    private fun injectionFailedReset() {
        injectionInFlight = false
        clearInjectionTimeout()
    }

    private fun clearInjectionTimeout() {
        injectionTimeout?.let { BridgeCore.handler.removeCallbacks(it) }
        injectionTimeout = null
    }

    /** WebView 销毁时调用，递增代次并取消所有尚未触发的注入超时回调。 */
    fun onDestroy() {
        BridgeCore.runOnUiThread {
            generation++
            isJSLoaded = false
            injectionInFlight = false
            clearInjectionTimeout()
        }
    }

    companion object {
        private const val TAG = "BridgeInjector"
        private const val INJECTION_PROGRESS = 75
        private const val INJECTION_TIMEOUT_MS = 10_000L
    }
}
