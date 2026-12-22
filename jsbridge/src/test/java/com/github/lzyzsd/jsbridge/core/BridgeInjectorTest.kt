package com.github.lzyzsd.jsbridge.core

import android.content.Context
import android.os.Looper
import android.webkit.ValueCallback
import com.github.lzyzsd.jsbridge.BridgeError
import com.github.lzyzsd.jsbridge.BridgeWebView
import com.github.lzyzsd.jsbridge.OnBridgeCallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BridgeInjectorTest {

    private lateinit var webView: RecordingBridgeWebView

    @Before
    fun setUp() {
        webView = RecordingBridgeWebView(RuntimeEnvironment.getApplication())
        loadPage("file:///android_asset/test.html")
    }

    @Test
    fun progressCallbacksInjectOnlyOncePerPage() {
        webView.bridgeInjector.onProgressChanged(webView, 80)
        webView.bridgeInjector.onProgressChanged(webView, 90)
        webView.bridgeInjector.onProgressChanged(webView, 100)

        assertEquals(1, webView.scripts.size)
        assertTrue(webView.bridgeInjector.isJSLoaded)
    }

    @Test
    fun pageFinishedTriggersInjectionWhenProgressDidNot() {
        webView.onPageFinished(webView, webView.url)

        assertEquals(1, webView.scripts.size)
        assertTrue(webView.bridgeInjector.isJSLoaded)
    }

    @Test
    fun failedInjectionFailsQueuedCallbackWithMethodName() {
        webView.evaluationResult = "false"
        val callback = RecordingCallback()
        webView.callHandler("injectionFailure", null, callback)

        webView.onPageFinished(webView, webView.url)

        assertEquals("BRIDGE_INJECTION_FAILED", callback.errors.single().code)
        assertEquals("injectionFailure", callback.errors.single().handlerName)
    }

    @Test
    fun staleInjectionCallbackDoesNotReadyNextPage() {
        webView.deferEvaluation = true
        webView.callHandler("nextPageMethod", null, RecordingCallback())
        webView.bridgeInjector.onProgressChanged(webView, 80)
        assertEquals(1, webView.scripts.size)

        loadPage("file:///android_asset/next.html")
        webView.respondToEvaluation(0)

        assertEquals(1, webView.scripts.size)
        webView.onPageFinished(webView, webView.url)
        webView.respondToEvaluation(1)
        assertEquals(3, webView.scripts.size)
    }

    @Test
    fun destroyCancelsInjectionTimeout() {
        webView.deferEvaluation = true
        val callback = RecordingCallback()
        webView.callHandler("destroyDuringInjection", null, callback)
        webView.bridgeInjector.onProgressChanged(webView, 80)

        webView.bridgeInjector.onDestroy()
        webView.messageDispatcher.onDestory()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))

        assertEquals(1, callback.errors.size)
        assertEquals("BRIDGE_DESTROYED", callback.errors.single().code)
        assertEquals("destroyDuringInjection", callback.errors.single().handlerName)
    }

    private fun loadPage(url: String) {
        webView.loadUrl(url)
        webView.onPageStarted(webView, url, null)
    }

    private class RecordingBridgeWebView(context: Context) : BridgeWebView(context) {
        val scripts = ArrayList<String>()
        var evaluationResult = "true"
        var deferEvaluation = false
        private val deferredCallbacks = ArrayList<ValueCallback<String>?>()

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            scripts.add(script)
            if (resultCallback != null) {
                if (deferEvaluation) {
                    deferredCallbacks.add(resultCallback)
                } else {
                    resultCallback.onReceiveValue(evaluationResult)
                }
            }
        }

        fun respondToEvaluation(index: Int) {
            deferredCallbacks[index]?.onReceiveValue(evaluationResult)
        }
    }

    private class RecordingCallback : OnBridgeCallback {
        val errors = ArrayList<BridgeError>()

        override fun onCallBack(data: String?) {
        }

        override fun onError(error: BridgeError) {
            errors.add(error)
        }
    }
}
