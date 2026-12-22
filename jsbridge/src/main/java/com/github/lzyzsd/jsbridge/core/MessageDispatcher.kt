package com.github.lzyzsd.jsbridge.core

import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.ValueCallback
import android.webkit.WebView
import com.github.lzyzsd.jsbridge.BridgeError
import com.github.lzyzsd.jsbridge.BridgeHandler
import com.github.lzyzsd.jsbridge.BridgeWebView
import com.github.lzyzsd.jsbridge.JSRequest
import com.github.lzyzsd.jsbridge.JSResponse
import com.github.lzyzsd.jsbridge.OnBridgeCallback
import com.github.lzyzsd.jsbridge.OnPageLoadListener
import com.github.lzyzsd.jsbridge.WebViewJavascriptBridge
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class MessageDispatcher(val webView: WebView) : WebViewJavascriptBridge, OnPageLoadListener {

    private data class PendingCallback(
        val callback: OnBridgeCallback,
        val handlerName: String,
        var pageId: Long
    )

    private data class PendingNativeHandler(
        val callbackId: String,
        val handlerName: String?,
        val pageId: Long,
        val completed: AtomicBoolean = AtomicBoolean(false)
    )

    private val mCallbacks: HashMap<String, PendingCallback> = HashMap()
    private val pendingNativeHandlers: HashMap<String, PendingNativeHandler> = HashMap()
    private val messageHandlers: HashMap<String, BridgeHandler> = HashMap()
    private val mStartupRequests: ArrayList<JSRequest> = ArrayList()

    private var mUniqueId: Long = 0L

    @Volatile
    private var isDestoryed = false

    @Volatile
    private var isJSLoaded = false

    @Volatile
    private var bridgeAllowed = true

    @Volatile
    private var hasStartedPage = false

    @Volatile
    private var pageGeneration = 0L

    @Volatile
    private var injectionFailed = false

    @Volatile
    var defaultHandler: BridgeHandler = object : BridgeHandler {
        override fun handler(data: String?, function: OnBridgeCallback?) {
        }
    }

    val mActivity by lazy {
        BridgeWebView.context2Activity(webView.context)
    }

    var mGson = GsonBuilder().create()

    override fun onWebViewJavascriptBridgeReady() {
        BridgeCore.runOnUiThread {
            if (isDestory() || !bridgeAllowed) {
                return@runOnUiThread
            }
            injectionFailed = false
            isJSLoaded = true
            val requests = ArrayList(mStartupRequests)
            mStartupRequests.clear()
            requests.forEach { request ->
                if (request.pageId == pageGeneration.toString()) {
                    dispatchMessage(request)
                } else {
                    completePendingError(
                        request.callbackId,
                        BridgeError("STALE_PAGE_REQUEST", "The request belongs to a previous page", handlerName(request))
                    )
                }
            }
        }
    }

    override fun sendToWeb(data: String?) {
        sendToWeb(data, null)
    }

    override fun sendToWeb(data: String?, responseCallback: OnBridgeCallback?) {
        doSend(null, data, responseCallback)
    }

    fun callHandler(handlerName: String?, data: Any?, callBack: OnBridgeCallback?) {
        doSend(handlerName, data, callBack)
    }

    override fun sendWithFunctionToWeb(
        function: String?,
        callback: ValueCallback<String>?,
        vararg values: Any?
    ) {
        BridgeCore.runOnUiThread {
            if (function == null) {
                callback?.onReceiveValue(null)
                logError(null, "INVALID_JAVASCRIPT_FUNCTION", "function is null")
                return@runOnUiThread
            }
            val jsCommand = try {
                String.format(function, *values)
            } catch (exception: Exception) {
                callback?.onReceiveValue(null)
                logError(function, "INVALID_JAVASCRIPT_FUNCTION", exception.message, exception)
                return@runOnUiThread
            }
            if (isDestory()) {
                callback?.onReceiveValue(null)
                return@runOnUiThread
            }
            try {
                webView.evaluateJavascript(jsCommand, callback)
            } catch (exception: Exception) {
                callback?.onReceiveValue(null)
                logError(function, "JAVASCRIPT_EXECUTION_FAILED", exception.message, exception)
            }
        }
    }

    override fun onResponseFromWeb(data: String?) {
        BridgeCore.runOnUiThread { handleResponseFromWeb(data) }
    }

    private fun handleResponseFromWeb(data: String?) {
        if (isDestory() || !bridgeAllowed) {
            return
        }
        var responseId: String? = null
        var pendingCallback: PendingCallback? = null
        try {
            val jsElement = mGson.fromJson<JsonElement>(data, JsonElement::class.java)
            if (jsElement !is JsonObject) {
                throw IllegalArgumentException("Response must be a JSON object")
            }
            responseId = readString(jsElement, "responseId")
            if (responseId.isNullOrEmpty()) {
                throw IllegalArgumentException("responseId is required")
            }
            pendingCallback = mCallbacks[responseId]
            val responsePageId = readString(jsElement, "pageId")
            if (!responsePageId.isNullOrEmpty() && responsePageId != pageGeneration.toString()) {
                logError(
                    pendingCallback?.handlerName,
                    "STALE_PAGE_RESPONSE",
                    "responseId=$responseId pageId=$responsePageId"
                )
                completePendingError(
                    responseId,
                    BridgeError(
                        "STALE_PAGE_RESPONSE",
                        "The response belongs to a previous page",
                        pendingCallback?.handlerName
                    )
                )
                return
            }

            val errorElement = jsElement.get("error")
            if (errorElement != null && !errorElement.isJsonNull) {
                val error = mGson.fromJson<BridgeError>(errorElement, BridgeError::class.java)
                    ?: BridgeError("JAVASCRIPT_HANDLER_FAILED", "JavaScript handler failed", pendingCallback?.handlerName)
                if (error.code.isNullOrEmpty()) {
                    error.code = "JAVASCRIPT_HANDLER_FAILED"
                }
                if (error.message.isNullOrEmpty()) {
                    error.message = error.code
                }
                if (error.handlerName == null) {
                    error.handlerName = pendingCallback?.handlerName
                }
                completePendingError(responseId, error)
                return
            }

            val responseData = readData(jsElement.get("responseData"))
            val completed = mCallbacks.remove(responseId)
            if (completed != null) {
                try {
                    completed.callback.onCallBack(responseData)
                } catch (exception: Exception) {
                    logError(
                        completed.handlerName,
                        "RESPONSE_CALLBACK_EXCEPTION",
                        exception.message,
                        exception
                    )
                }
            }
        } catch (exception: Exception) {
            logError(
                pendingCallback?.handlerName,
                "INVALID_JAVASCRIPT_RESPONSE",
                "responseId=${responseId ?: "<unknown>"} ${exception.message}",
                exception
            )
            if (!responseId.isNullOrEmpty()) {
                completePendingError(
                    responseId,
                    BridgeError(
                        "INVALID_JAVASCRIPT_RESPONSE",
                        exception.message ?: "Invalid JavaScript response",
                        pendingCallback?.handlerName
                    )
                )
            }
        }
    }

    override fun callFromWeb(data: String?) {
        BridgeCore.runOnUiThread { handleCallFromWeb(data) }
    }

    private fun handleCallFromWeb(data: String?) {
        if (isDestory() || !bridgeAllowed) {
            return
        }
        var handlerName: String? = null
        var callbackId: String? = null
        try {
            val jsElement = mGson.fromJson<JsonElement>(data, JsonElement::class.java)
            if (jsElement !is JsonObject) {
                throw IllegalArgumentException("Request must be a JSON object")
            }
            handlerName = readString(jsElement, "handlerName")
            callbackId = readString(jsElement, "callbackId")
            val requestPageId = readString(jsElement, "pageId")
            if (!requestPageId.isNullOrEmpty() && requestPageId != pageGeneration.toString()) {
                logError(handlerName, "STALE_PAGE_REQUEST", "callbackId=$callbackId")
                return
            }
            val requestData = readData(jsElement.get("data"))
            val bridgeHandler = if (!handlerName.isNullOrEmpty()) {
                messageHandlers[handlerName] ?: defaultHandler
            } else {
                defaultHandler
            }
            invokeNativeHandler(bridgeHandler, handlerName, requestData, callbackId)
        } catch (exception: Exception) {
            logError(handlerName, "INVALID_WEB_REQUEST", exception.message, exception)
            if (!callbackId.isNullOrEmpty()) {
                sendResponseToWeb(
                    null,
                    callbackId,
                    BridgeError(
                        "INVALID_WEB_REQUEST",
                        exception.message ?: "Invalid web request",
                        handlerName
                    ),
                    pageGeneration
                )
            }
        }
    }

    private fun invokeNativeHandler(
        bridgeHandler: BridgeHandler,
        handlerName: String?,
        requestData: String?,
        callbackId: String?
    ) {
        val requestPage = pageGeneration
        val pending = PendingNativeHandler(callbackId.orEmpty(), handlerName, requestPage)
        if (!callbackId.isNullOrEmpty()) {
            pendingNativeHandlers[callbackId] = pending
        }

        fun complete(data: Any?, error: BridgeError?) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                BridgeCore.runOnUiThread { complete(data, error) }
                return
            }
            if (!pending.completed.compareAndSet(false, true)) {
                logError(handlerName, "DUPLICATE_RESPONSE", "The Native handler has already responded")
                return
            }
            if (!callbackId.isNullOrEmpty()) {
                pendingNativeHandlers.remove(callbackId)
            }
            if (requestPage != pageGeneration) {
                logError(handlerName, "STALE_PAGE_RESPONSE", "The Native handler responded after navigation")
                return
            }
            if (!callbackId.isNullOrEmpty()) {
                sendResponseToWeb(data, callbackId, error, requestPage)
            }
        }

        try {
            bridgeHandler.handler(requestData, object : OnBridgeCallback {
                override fun onCallBack(data: String?) {
                    complete(data, null)
                }

                override fun onError(error: BridgeError) {
                    if (error.handlerName == null) {
                        error.handlerName = handlerName
                    }
                    complete(null, error)
                }
            })
        } catch (exception: Exception) {
            logError(handlerName, "HANDLER_EXCEPTION", exception.message, exception)
            complete(null, BridgeError("HANDLER_EXCEPTION", exception.message ?: "Native handler failed", handlerName))
        }
    }

    private fun cancelNativeHandlers(code: String, message: String) {
        val requests = ArrayList(pendingNativeHandlers.values)
        pendingNativeHandlers.clear()
        requests.forEach { pending ->
            if (pending.completed.compareAndSet(false, true)) {
                logError(pending.handlerName, code, message)
            }
        }
    }

    fun updateDefaultHandler(handler: BridgeHandler) {
        BridgeCore.runOnUiThread {
            if (!isDestory()) {
                defaultHandler = handler
            }
        }
    }

    override fun isDestory(): Boolean {
        return isDestoryed || mActivity?.isFinishing == true || mActivity?.isDestroyed == true
    }

    override fun isBridgeAllowed(): Boolean {
        return !isDestory() && bridgeAllowed
    }

    internal fun currentPageGeneration(): Long {
        return pageGeneration
    }

    internal fun onPageStarted(url: String?, allowed: Boolean) {
        BridgeCore.runOnUiThread { handlePageStarted(allowed) }
    }

    private fun handlePageStarted(allowed: Boolean) {
        if (isDestory()) {
            return
        }
        val previousPageReady = isJSLoaded
        pageGeneration++
        isJSLoaded = false
        injectionFailed = false
        bridgeAllowed = allowed
        cancelNativeHandlers("PAGE_CLOSED", "The page navigated before the Native handler completed")

        if (hasStartedPage && previousPageReady) {
            failAllPending("PAGE_CLOSED", "The page navigated before the request completed")
        } else {
            mStartupRequests.forEach { request ->
                request.pageId = pageGeneration.toString()
                request.callbackId?.let { callbackId ->
                    mCallbacks[callbackId]?.pageId = pageGeneration
                }
            }
        }
        hasStartedPage = true
        if (!allowed) {
            failAllPending("ORIGIN_NOT_ALLOWED", "The current page origin is not allowed to use JsBridge")
        }
    }

    internal fun onBridgeInjectionFailed(message: String) {
        BridgeCore.runOnUiThread {
            if (isDestory()) {
                return@runOnUiThread
            }
            injectionFailed = true
            isJSLoaded = false
            failAllPending("BRIDGE_INJECTION_FAILED", message)
        }
    }

    private fun doSend(handlerName: String?, data: Any?, responseCallback: OnBridgeCallback?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            BridgeCore.runOnUiThread { doSend(handlerName, data, responseCallback) }
            return
        }
        val resolvedHandlerName = handlerName ?: DEFAULT_HANDLER_NAME
        when {
            isDestory() -> {
                notifyImmediateError(
                    responseCallback,
                    BridgeError("BRIDGE_DESTROYED", "The WebView has been destroyed", resolvedHandlerName)
                )
                return
            }
            !bridgeAllowed -> {
                notifyImmediateError(
                    responseCallback,
                    BridgeError("ORIGIN_NOT_ALLOWED", "The current page origin is not allowed", resolvedHandlerName)
                )
                return
            }
            injectionFailed -> {
                notifyImmediateError(
                    responseCallback,
                    BridgeError("BRIDGE_INJECTION_FAILED", "The bridge injection has failed", resolvedHandlerName)
                )
                return
            }
        }

        val request = JSRequest()
        request.pageId = pageGeneration.toString()
        request.handlerName = handlerName
        try {
            request.data = when (data) {
                null -> null
                is String -> data
                else -> mGson.toJson(data)
            }
        } catch (exception: Exception) {
            notifyImmediateError(
                responseCallback,
                BridgeError("REQUEST_SERIALIZATION_FAILED", exception.message, resolvedHandlerName),
                exception
            )
            return
        }

        if (responseCallback != null) {
            val callbackId = String.format(
                BridgeCore.CALLBACK_ID_FORMAT,
                (++mUniqueId).toString() + BridgeCore.UNDERLINE_STR + SystemClock.elapsedRealtime()
            )
            request.callbackId = callbackId
            val pending = PendingCallback(responseCallback, resolvedHandlerName, pageGeneration)
            mCallbacks[callbackId] = pending
        }
        queueMessage(request)
    }

    private fun queueMessage(message: JSRequest) {
        if (!isJSLoaded) {
            mStartupRequests.add(message)
        } else {
            dispatchMessage(message)
        }
    }

    private fun dispatchMessage(message: Any) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            BridgeCore.runOnUiThread { dispatchMessage(message) }
            return
        }
        if (isDestory()) {
            return
        }
        val handlerName = when (message) {
            is JSRequest -> handlerName(message)
            is JSResponse -> message.error?.handlerName ?: "<response>"
            else -> "<unknown>"
        }
        try {
            val messageJson = JSONObject.quote(mGson.toJson(message))
            val javascriptCommand = String.format(BridgeCore.SCRIPT_DISPATCH_MESSAGE, messageJson)
            webView.evaluateJavascript(javascriptCommand, null)
        } catch (exception: Exception) {
            logError(handlerName, "JAVASCRIPT_DISPATCH_FAILED", exception.message, exception)
            if (message is JSRequest) {
                completePendingError(
                    message.callbackId,
                    BridgeError("JAVASCRIPT_DISPATCH_FAILED", exception.message, handlerName(message))
                )
            }
        }
    }

    fun sendResponseToWeb(data: Any?, callbackId: String?) {
        sendResponseToWeb(data, callbackId, null, pageGeneration)
    }

    private fun sendResponseToWeb(
        data: Any?,
        callbackId: String?,
        error: BridgeError?,
        requestPage: Long
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            BridgeCore.runOnUiThread { sendResponseToWeb(data, callbackId, error, requestPage) }
            return
        }
        if (callbackId.isNullOrEmpty() || isDestory()) {
            return
        }
        if (requestPage != pageGeneration) {
            logError(error?.handlerName, "STALE_PAGE_RESPONSE", "callbackId=$callbackId")
            return
        }
        val response = JSResponse()
        response.responseId = callbackId
        response.pageId = requestPage.toString()
        response.error = error
        try {
            response.responseData = when {
                error != null -> null
                data is String -> data
                else -> mGson.toJson(data)
            }
        } catch (exception: Exception) {
            response.responseData = null
            response.error = BridgeError(
                "RESPONSE_SERIALIZATION_FAILED",
                exception.message,
                error?.handlerName
            )
            logError(error?.handlerName, "RESPONSE_SERIALIZATION_FAILED", exception.message, exception)
        }
        dispatchMessage(response)
    }

    private fun completePendingError(callbackId: String?, error: BridgeError) {
        if (callbackId.isNullOrEmpty()) {
            return
        }
        val pending = mCallbacks.remove(callbackId) ?: return
        mStartupRequests.removeAll { it.callbackId == callbackId }
        if (error.handlerName == null) {
            error.handlerName = pending.handlerName
        }
        notifyError(pending, error)
    }

    private fun failAllPending(code: String, message: String) {
        val pendingCallbacks = ArrayList(mCallbacks.values)
        val startupRequests = ArrayList(mStartupRequests)
        mCallbacks.clear()
        mStartupRequests.clear()
        pendingCallbacks.forEach { pending ->
            notifyError(pending, BridgeError(code, message, pending.handlerName))
        }
        startupRequests.forEach { request ->
            if (request.callbackId == null) {
                logError(handlerName(request), code, message)
            }
        }
    }

    private fun notifyImmediateError(
        callback: OnBridgeCallback?,
        error: BridgeError,
        exception: Exception? = null
    ) {
        logError(error.handlerName, error.code, error.message, exception)
        if (callback != null) {
            notifyError(PendingCallback(callback, error.handlerName ?: DEFAULT_HANDLER_NAME, pageGeneration), error)
        }
    }

    private fun notifyError(pending: PendingCallback, error: BridgeError) {
        logError(pending.handlerName, error.code, error.message)
        try {
            pending.callback.onError(error)
        } catch (exception: Exception) {
            logError(pending.handlerName, "ERROR_CALLBACK_EXCEPTION", exception.message, exception)
        }
    }

    private fun readString(jsonObject: JsonObject, name: String): String? {
        val element = jsonObject.get(name) ?: return null
        if (element.isJsonNull) {
            return null
        }
        if (!element.isJsonPrimitive) {
            throw IllegalArgumentException("$name must be a string")
        }
        return element.asString
    }

    private fun readData(dataElement: JsonElement?): String? {
        if (dataElement == null) {
            return null
        }
        return if (dataElement.isJsonPrimitive) dataElement.asString else mGson.toJson(dataElement)
    }

    private fun handlerName(request: JSRequest): String {
        return request.handlerName ?: DEFAULT_HANDLER_NAME
    }

    private fun logError(
        handlerName: String?,
        code: String,
        message: String?,
        exception: Exception? = null
    ) {
        val logMessage = "handlerName=${handlerName ?: "<default>"} code=$code message=${message ?: code}"
        if (exception == null) {
            Log.e(TAG, logMessage)
        } else {
            Log.e(TAG, logMessage, exception)
        }
    }

    fun onDestory() {
        BridgeCore.runOnUiThread {
            if (isDestoryed) {
                return@runOnUiThread
            }
            isDestoryed = true
            isJSLoaded = false
            bridgeAllowed = false
            cancelNativeHandlers("BRIDGE_DESTROYED", "The WebView has been destroyed")
            failAllPending("BRIDGE_DESTROYED", "The WebView has been destroyed")
            messageHandlers.clear()
        }
    }

    fun registerHandler(handlerName: String?, handler: BridgeHandler?) {
        BridgeCore.runOnUiThread {
            if (handler != null && !handlerName.isNullOrEmpty() && !isDestory()) {
                messageHandlers[handlerName] = handler
            }
        }
    }

    fun unregisterHandler(handlerName: String?) {
        BridgeCore.runOnUiThread {
            if (!handlerName.isNullOrEmpty()) {
                messageHandlers.remove(handlerName)
            }
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        onPageStarted(url, true)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
    }

    companion object {
        private const val TAG = "MessageDispatcher"
        private const val DEFAULT_HANDLER_NAME = "send"
    }
}
