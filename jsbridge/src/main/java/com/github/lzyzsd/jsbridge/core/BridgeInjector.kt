package com.github.lzyzsd.jsbridge.core

import android.graphics.Bitmap
import android.util.Log
import android.webkit.WebView
import com.github.lzyzsd.jsbridge.BridgeWebView
import com.github.lzyzsd.jsbridge.OnPageLoadListener
import com.github.lzyzsd.jsbridge.OnProgressChangedListener

class BridgeInjector(val bridgeWebview: BridgeWebView) : OnPageLoadListener,
    OnProgressChangedListener {

    var mProgress = 0
        private set
    var isJSLoaded = false
        private set

    private var injectionInFlight = false
    private var generation = 0L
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
        if (newProgress >= INJECTION_PROGRESS) {
            injectJsBridge()
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        generation++
        mProgress = 0
        isJSLoaded = false
        injectionInFlight = false
        injectionTimeout?.let { BridgeCore.handler.removeCallbacks(it) }
        injectionTimeout = null
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        if (!isJSLoaded) {
            injectJsBridge()
        }
    }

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
                        if (currentGeneration != generation) {
                            return@runOnUiThread
                        }
                        clearInjectionTimeout()
                        injectionInFlight = false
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
