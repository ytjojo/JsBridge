package com.github.lzyzsd.jsbridge

import android.webkit.ValueCallback
import com.github.lzyzsd.jsbridge.core.BridgeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AndroidJavascriptInterfaceTest {

    private lateinit var bridge: RecordingBridge
    private lateinit var javascriptInterface: AndroidJavascriptInterface

    @Before
    fun setUp() {
        bridge = RecordingBridge()
        javascriptInterface = AndroidJavascriptInterface(bridge)
    }

    @Test
    fun allowedBridgeDeliversCallAndResponseFromWeb() {
        javascriptInterface.callFromWeb("request")
        javascriptInterface.onResponseFromWeb("response")

        assertEquals(listOf("request"), bridge.requests)
        assertEquals(listOf("response"), bridge.responses)
    }

    @Test
    fun disallowedBridgeRejectsCallAndResponseFromWeb() {
        bridge.allowed = false

        javascriptInterface.callFromWeb("bad-request")
        javascriptInterface.onResponseFromWeb("bad-response")

        assertTrue(bridge.requests.isEmpty())
        assertTrue(bridge.responses.isEmpty())
    }

    @Test
    fun nullPayloadsAreSafelyIgnored() {
        javascriptInterface.callFromWeb(null)
        javascriptInterface.onResponseFromWeb(null)

        assertTrue(bridge.requests.isEmpty())
        assertTrue(bridge.responses.isEmpty())
    }

    @Test
    fun debugStateMatchesBridgeConfiguration() {
        assertEquals(BridgeCore.isDebug.toString(), javascriptInterface.isDebug())
    }

    private class RecordingBridge : WebViewJavascriptBridge {
        val requests = ArrayList<String>()
        val responses = ArrayList<String>()
        var allowed = true

        override fun sendToWeb(data: String?) {
        }

        override fun sendToWeb(data: String?, responseCallback: OnBridgeCallback?) {
        }

        override fun sendWithFunctionToWeb(
            function: String?,
            valueCallback: ValueCallback<String>?,
            vararg values: Any?
        ) {
        }

        override fun onResponseFromWeb(data: String?) {
            responses.add(data.orEmpty())
        }

        override fun callFromWeb(data: String?) {
            requests.add(data.orEmpty())
        }

        override fun isDestory(): Boolean = false

        override fun isBridgeAllowed(): Boolean = allowed

        override fun onWebViewJavascriptBridgeReady() {
        }
    }
}
