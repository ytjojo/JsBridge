package com.github.lzyzsd.jsbridge.core

import android.content.Context
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import com.github.lzyzsd.jsbridge.BridgeError
import com.github.lzyzsd.jsbridge.BridgeHandler
import com.github.lzyzsd.jsbridge.DefaultHandler
import com.github.lzyzsd.jsbridge.OnBridgeCallback
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MessageDispatcherTest {

    private lateinit var webView: RecordingWebView
    private lateinit var dispatcher: MessageDispatcher

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        webView = RecordingWebView(context)
        dispatcher = MessageDispatcher(webView)
    }

    @Test
    fun sendToWebCreatesDefaultHandlerMessage() {
        startReadyPage()

        dispatcher.sendToWeb("hello")

        val message = lastMessage()
        assertFalse(message.has("handlerName"))
        assertEquals("hello", message.get("data").asString)
    }

    @Test
    fun startupRequestSurvivesMultipleRedirectsBeforeReady() {
        val callback = RecordingCallback()
        dispatcher.callHandler("redirectMethod", "payload", callback)

        startPage()
        startPage()
        dispatcher.onWebViewJavascriptBridgeReady()

        val message = lastMessage()
        assertEquals("redirectMethod", message.get("handlerName").asString)
        assertEquals("payload", message.get("data").asString)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun navigationAfterReadyFailsPendingCallbackWithMethodName() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("oldPageMethod", "payload", callback)

        startPage()

        assertEquals(1, callback.errors.size)
        assertEquals("PAGE_CLOSED", callback.errors[0].code)
        assertEquals("oldPageMethod", callback.errors[0].handlerName)
    }

    @Test
    fun startupRequestIsDispatchedAfterPreviousTimeoutDuration() {
        val callback = RecordingCallback()
        dispatcher.callHandler("slowStartMethod", "payload", callback)

        idleMain(Duration.ofMinutes(31))
        startReadyPage()

        assertEquals("slowStartMethod", lastMessage().get("handlerName").asString)
        assertEquals("payload", lastMessage().get("data").asString)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun startupQueueKeepsMoreThanOneHundredRequests() {
        repeat(105) { index ->
            dispatcher.callHandler("startup$index", "payload$index", null)
        }

        startReadyPage()

        assertEquals(105, webView.commands.size)
        assertEquals("startup104", lastMessage().get("handlerName").asString)
    }

    @Test
    fun missingNamedNativeHandlerFallsBackToDefault() {
        startReadyPage()
        dispatcher.updateDefaultHandler(DefaultHandler())

        callFromWeb("missingMethod", "JS_1")

        val message = lastMessage()
        assertEquals("DefaultHandler response data.", message.get("responseData").asString)
        assertEquals("JS_1", message.get("responseId").asString)
    }

    @Test
    fun throwingNativeHandlerReturnsErrorAndLogsMethodName() {
        startReadyPage()
        dispatcher.registerHandler("brokenMethod", BridgeHandler { _, _ ->
            throw IllegalStateException("boom")
        })

        callFromWeb("brokenMethod", "JS_2")

        val error = lastMessage().getAsJsonObject("error")
        assertEquals("HANDLER_EXCEPTION", error.get("code").asString)
        assertEquals("brokenMethod", error.get("handlerName").asString)
        assertLogContains("handlerName=brokenMethod", "HANDLER_EXCEPTION")
    }

    @Test
    fun defaultNativeHandlerRespondsToSend() {
        startReadyPage()
        dispatcher.updateDefaultHandler(DefaultHandler())

        callFromWeb("send", "JS_3")

        val message = lastMessage()
        assertEquals("DefaultHandler response data.", message.get("responseData").asString)
        assertEquals("JS_3", message.get("responseId").asString)
    }

    @Test
    fun unconfiguredDefaultNativeHandlerRemainsSilent() {
        startReadyPage()

        callFromWeb("send", "JS_DEFAULT_SILENT")

        assertTrue(webView.commands.isEmpty())
    }

    @Test
    fun explicitNullRequestKeepsLegacyStringNullSemantics() {
        startReadyPage()
        val received = AtomicReference<String?>()
        dispatcher.registerHandler("nullRequest", BridgeHandler { data, _ -> received.set(data) })

        dispatcher.callFromWeb(
            JSONObject()
                .put("handlerName", "nullRequest")
                .put("callbackId", "JS_NULL_REQUEST")
                .put("data", JSONObject.NULL)
                .toString()
        )
        idleMain()

        assertEquals("null", received.get())
    }

    @Test
    fun nullNativeResponseKeepsLegacyStringNullSemantics() {
        startReadyPage()
        dispatcher.registerHandler("nullResponse", BridgeHandler { _, callback ->
            callback.onCallBack(null)
        })

        callFromWeb("nullResponse", "JS_NULL_RESPONSE")

        assertEquals("null", lastMessage().get("responseData").asString)
    }

    @Test
    fun nullJavaScriptResponseKeepsLegacyStringNullSemantics() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("nullFromJavaScript", null, callback)
        val callbackId = lastMessage().get("callbackId").asString

        dispatcher.onResponseFromWeb(
            JSONObject()
                .put("responseId", callbackId)
                .put("responseData", JSONObject.NULL)
                .toString()
        )

        assertEquals(listOf("null"), callback.data)
    }

    @Test
    fun nativeHandlerCanRespondAfterPreviousTimeoutDuration() {
        startReadyPage()
        val callbackReference = AtomicReference<OnBridgeCallback>()
        dispatcher.registerHandler("longLogin", BridgeHandler { _, callback ->
            callbackReference.set(callback)
        })
        callFromWeb("longLogin", "JS_4")
        idleMain(Duration.ofMinutes(31))

        callbackReference.get().onCallBack("login-success")
        idleMain()

        val message = lastMessage()
        assertFalse(message.has("error"))
        assertEquals("JS_4", message.get("responseId").asString)
        assertEquals("login-success", message.get("responseData").asString)
    }

    @Test
    fun navigationCancelsInboundHandler() {
        startReadyPage()
        dispatcher.registerHandler("cancelOnNavigation", BridgeHandler { _, _ -> })
        callFromWeb("cancelOnNavigation", "JS_5")

        startPage()
        idleMain(Duration.ofMinutes(31))

        assertTrue(webView.commands.isEmpty())
        assertLogContains("handlerName=cancelOnNavigation", "PAGE_CLOSED")
    }

    @Test
    fun outboundCallbackAcceptsResponseAfterPreviousTimeoutDuration() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("outboundLongTask", null, callback)
        val callbackId = lastMessage().get("callbackId").asString
        idleMain(Duration.ofMinutes(31))

        dispatcher.onResponseFromWeb(
            JSONObject()
                .put("responseId", callbackId)
                .put("responseData", "late-success")
                .toString()
        )

        assertEquals(listOf("late-success"), callback.data)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun responseCompletesCallbackOnlyOnce() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("respondOnce", null, callback)
        val callbackId = lastMessage().get("callbackId").asString
        val response = JSONObject()
            .put("responseId", callbackId)
            .put("responseData", "done")
            .toString()

        dispatcher.onResponseFromWeb(response)
        dispatcher.onResponseFromWeb(response)

        assertEquals(listOf("done"), callback.data)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun stalePageResponseFailsCallback() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("staleResponse", null, callback)
        val callbackId = lastMessage().get("callbackId").asString

        dispatcher.onResponseFromWeb(
            JSONObject()
                .put("responseId", callbackId)
                .put("responseData", "old")
                .put("pageId", "old-page")
                .toString()
        )

        assertTrue(callback.data.isEmpty())
        assertEquals("STALE_PAGE_RESPONSE", callback.errors.single().code)
        assertEquals("staleResponse", callback.errors.single().handlerName)
    }

    @Test
    fun destroyCompletesPendingAndRejectsNewCalls() {
        startReadyPage()
        val pending = RecordingCallback()
        dispatcher.callHandler("pendingOnDestroy", null, pending)

        dispatcher.onDestory()
        val afterDestroy = RecordingCallback()
        dispatcher.callHandler("afterDestroy", null, afterDestroy)

        assertEquals("BRIDGE_DESTROYED", pending.errors.single().code)
        assertEquals("pendingOnDestroy", pending.errors.single().handlerName)
        assertEquals("BRIDGE_DESTROYED", afterDestroy.errors.single().code)
        assertEquals("afterDestroy", afterDestroy.errors.single().handlerName)
    }

    @Test
    fun disallowedOriginRejectsCallsAndBridgeAccess() {
        startPage(allowed = false)
        val callback = RecordingCallback()

        dispatcher.callHandler("blockedMethod", null, callback)

        assertEquals("ORIGIN_NOT_ALLOWED", callback.errors.single().code)
        assertEquals("blockedMethod", callback.errors.single().handlerName)
        assertFalse(dispatcher.isBridgeAllowed())
    }

    @Test
    fun jsErrorWithoutCodeFallsBackToDefaultCodeAndMessage() {
        startReadyPage()
        val callback = RecordingCallback()
        dispatcher.callHandler("missingCodeMethod", null, callback)
        val callbackId = lastMessage().get("callbackId").asString

        dispatcher.onResponseFromWeb(
            JSONObject()
                .put("responseId", callbackId)
                .put("error", JSONObject().put("message", ""))
                .toString()
        )

        val error = callback.errors.single()
        assertEquals("JAVASCRIPT_HANDLER_FAILED", error.code)
        assertEquals("JAVASCRIPT_HANDLER_FAILED", error.message)
        assertEquals("missingCodeMethod", error.handlerName)
    }

    @Test
    fun backgroundCallIsMarshaledToMainThread() {
        startReadyPage()
        val thread = Thread {
            dispatcher.callHandler("backgroundMethod", "payload", null)
        }

        thread.start()
        thread.join()
        idleMain()

        assertEquals("backgroundMethod", lastMessage().get("handlerName").asString)
    }

    @Test
    fun backgroundNativeHandlerCompletionReturnsResponseOnMainThread() {
        startReadyPage()
        val callbackReference = AtomicReference<OnBridgeCallback>()
        dispatcher.registerHandler("backgroundResponse", BridgeHandler { _, callback ->
            callbackReference.set(callback)
        })
        callFromWeb("backgroundResponse", "JS_6")

        val thread = Thread { callbackReference.get().onCallBack("finished") }
        thread.start()
        thread.join()
        idleMain()

        val message = lastMessage()
        assertEquals("JS_6", message.get("responseId").asString)
        assertEquals("finished", message.get("responseData").asString)
    }

    @Test
    fun nativeHandlerResponseIsExactlyOnce() {
        startReadyPage()
        dispatcher.registerHandler("nativeOnce", BridgeHandler { _, callback ->
            callback.onCallBack("first")
            callback.onCallBack("second")
        })

        callFromWeb("nativeOnce", "JS_NATIVE_ONCE")

        assertEquals(1, webView.commands.size)
        assertEquals("first", lastMessage().get("responseData").asString)
        assertLogContains("handlerName=nativeOnce", "DUPLICATE_RESPONSE")
    }

    @Test
    fun malformedRequestReturnsErrorWithParsedMethodName() {
        startReadyPage()

        dispatcher.callFromWeb(
            JSONObject()
                .put("handlerName", "malformedMethod")
                .put("callbackId", "JS_7")
                .put("pageId", JSONObject())
                .toString()
        )

        val error = lastMessage().getAsJsonObject("error")
        assertEquals("INVALID_WEB_REQUEST", error.get("code").asString)
        assertEquals("malformedMethod", error.get("handlerName").asString)
        assertLogContains("handlerName=malformedMethod", "INVALID_WEB_REQUEST")
    }

    private fun startPage(allowed: Boolean = true) {
        dispatcher.onPageStarted("file:///android_asset/test.html", allowed)
        idleMain()
    }

    private fun startReadyPage() {
        startPage()
        dispatcher.onWebViewJavascriptBridgeReady()
        idleMain()
    }

    private fun callFromWeb(handlerName: String, callbackId: String) {
        dispatcher.callFromWeb(
            JSONObject()
                .put("handlerName", handlerName)
                .put("callbackId", callbackId)
                .toString()
        )
        idleMain()
    }

    private fun lastMessage(): JsonObject {
        assertTrue("Expected a dispatched JavaScript message", webView.commands.isNotEmpty())
        val command = webView.commands.last()
        val marker = "WebViewJavascriptBridge._dispatchMessage("
        val start = command.indexOf(marker) + marker.length
        val end = command.lastIndexOf(");}())")
        val quotedJson = command.substring(start, end)
        val messageJson = JSONTokener(quotedJson).nextValue() as String
        return JsonParser.parseString(messageJson).asJsonObject
    }

    private fun idleMain(duration: Duration = Duration.ZERO) {
        shadowOf(Looper.getMainLooper()).idleFor(duration)
    }

    private fun assertLogContains(handlerName: String, code: String) {
        assertTrue(
            ShadowLog.getLogs().any { item ->
                item.tag == "MessageDispatcher" &&
                    item.msg.contains(handlerName) && item.msg.contains(code)
            }
        )
    }

    private class RecordingWebView(context: Context) : WebView(context) {
        val commands = ArrayList<String>()

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            commands.add(script)
        }
    }

    private class RecordingCallback : OnBridgeCallback {
        val data = ArrayList<String?>()
        val errors = ArrayList<BridgeError>()

        override fun onCallBack(data: String?) {
            this.data.add(data)
        }

        override fun onError(error: BridgeError) {
            errors.add(error)
        }
    }
}
