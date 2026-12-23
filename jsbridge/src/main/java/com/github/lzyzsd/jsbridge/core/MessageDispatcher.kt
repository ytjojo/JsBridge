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

/**
 * Native 与 WebView 双向通信的核心调度器，负责消息路由、回调表管理、页面代次隔离与错误收敛。
 *
 * <h3>核心设计不变量</h3>
 * <ol>
 *   <li><b>主线程串行化</b>：所有可变集合（[mCallbacks]、[pendingNativeHandlers]、[messageHandlers]、
 *       [mStartupRequests]）以及 `webView.evaluateJavascript` 调用均收敛至主线程执行，无需额外锁。</li>
 *   <li><b>页面代次（[pageGeneration]）防串页</b>：每次 `onPageStarted` 递增代次；
 *       <ul>
 *         <li>首次就绪前（含多次 302 重定向）：[mStartupRequests] 中的请求会重绑到新代次并保留至就绪后冲刷。</li>
 *         <li>就绪后再跳转：直接以 `PAGE_CLOSED` 失败所有在途 Native→JS 回调并取消在途 JS→Native 处理器。</li>
 *       </ul>
 *   </li>
 *   <li><b>无固定超时、事件驱动清理</b>：跨端回调不设时间上限，仅在收到对端响应、页面跳转、来源拒绝或
 *       WebView 销毁时结束，适配登录/授权等长耗时交互。</li>
 *   <li><b>一次性回调保证</b>：出站回调通过 `mCallbacks.remove` 保证只触发一次；入站 Native 处理器通过
 *       [PendingNativeHandler.completed]（`AtomicBoolean`）防止业务方重复回调。</li>
 * </ol>
 */
class MessageDispatcher(val webView: WebView) : WebViewJavascriptBridge, OnPageLoadListener {

    /** 等待 JS 侧响应的 Native→JS 出站回调记录。 */
    private data class PendingCallback(
        val callback: OnBridgeCallback,
        val handlerName: String,
        var pageId: Long
    )

    /** 正在执行中的 JS→Native 入站请求记录，用于页面跳转/销毁时取消以及防重复回包。 */
    private data class PendingNativeHandler(
        val callbackId: String,
        val handlerName: String?,
        val pageId: Long,
        val completed: AtomicBoolean = AtomicBoolean(false)
    )

    /** Native→JS 出站待响应回调表（key = callbackId）。 */
    private val mCallbacks: HashMap<String, PendingCallback> = HashMap()

    /** JS→Native 入站在途处理器表（key = JS 侧传入的 callbackId）。 */
    private val pendingNativeHandlers: HashMap<String, PendingNativeHandler> = HashMap()

    /** 已注册的具名 Native 处理器映射表（key = handlerName）。 */
    private val messageHandlers: HashMap<String, BridgeHandler> = HashMap()

    /** JS 桥接尚未就绪（[isJSLoaded] == false）期间暂存的 Native→JS 启动请求队列。 */
    private val mStartupRequests: ArrayList<JSRequest> = ArrayList()

    /** 出站 callbackId 递增序列号，配合 `elapsedRealtime` 保证单进程内唯一。 */
    private var mUniqueId: Long = 0L

    /** 桥接是否已执行 [onDestory]。 */
    @Volatile
    private var isDestoryed = false

    /** 当前页 JS 桥接脚本是否已就绪。 */
    @Volatile
    private var isJSLoaded = false

    /** 当前页来源是否通过 Origin 白名单校验。 */
    @Volatile
    private var bridgeAllowed = true

    /** 是否已至少经历过一次 `onPageStarted`，用于区分冷启动排队与页面就绪后跳转。 */
    @Volatile
    private var hasStartedPage = false

    /** 单调递增的页面代次号，用于隔离不同页面之间的异步请求与响应。 */
    @Volatile
    private var pageGeneration = 0L

    /** 当前页脚本注入是否已失败；为 true 时新发起的调用会立即以 `BRIDGE_INJECTION_FAILED` 失败。 */
    @Volatile
    private var injectionFailed = false

    /** 未匹配到具名处理器或调用默认 `send` 时的兜底 Native 处理器。 */
    @Volatile
    var defaultHandler: BridgeHandler = object : BridgeHandler {
        override fun handler(data: String?, function: OnBridgeCallback?) {
        }
    }

    /** 宿主 Activity 引用（用于判断 Activity 是否处于 finishing/destroyed 状态）。 */
    val mActivity by lazy {
        BridgeWebView.context2Activity(webView.context)
    }

    var mGson = GsonBuilder().create()

    /**
     * JS 桥接脚本注入就绪后调用：标记 [isJSLoaded] 为 true，并按序冲刷属于当前代次的 [mStartupRequests]。
     */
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

    /** Native 调用 JS 侧具名处理器（任意线程可调用，内部自动切回主线程）。 */
    fun callHandler(handlerName: String?, data: Any?, callBack: OnBridgeCallback?) {
        doSend(handlerName, data, callBack)
    }

    /**
     * 通过 `String.format` 格式化后直接执行自定义 JS 代码片段（不经过桥接协议封装）。
     * 格式化失败、WebView 已销毁或执行异常时均保证回调 `onReceiveValue(null)`。
     */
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

    /**
     * 解析并派发 JS 侧回传的响应 JSON：
     * 1. 校验 `responseId` 与可选的 `pageId`（若携带且与当前 [pageGeneration] 不符则按 `STALE_PAGE_RESPONSE` 失败）；
     * 2. 若包含 `error` 字段，反序列化并补齐缺省 `code`/`message`/`handlerName` 后回调 `onError`；
     * 3. 否则从 [mCallbacks] 移除条目并一次性触发 `onCallBack`，隔离业务回调抛出的异常。
     */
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

    /**
     * 解析并路由 JS 侧发起的调用请求：
     * 按 `handlerName` 查找已注册的 [BridgeHandler]，未命中时统一回退到 [defaultHandler]。
     * 若请求 JSON 格式非法且携带 `callbackId`，会向 JS 回传 `INVALID_WEB_REQUEST` 结构化错误。
     */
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

    /**
     * 执行 Native 处理器并包装一次性回调：
     * - 支持业务处理器在子线程回调 `onCallBack`/`onError`（内部自动切回主线程）；
     * - 通过 `AtomicBoolean` 拦截重复响应并记录 `DUPLICATE_RESPONSE`；
     * - 通过捕获的 `requestPage` 与当前 [pageGeneration] 比对，丢弃跨页延迟响应；
     * - 同步抛出的异常会被捕获并转为 `HANDLER_EXCEPTION` 回传给 JS。
     */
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

    /** 页面跳转或销毁时标记所有尚未完成的入站 Native 处理器为已结束，阻止其后续回包。 */
    private fun cancelNativeHandlers(code: String, message: String) {
        val requests = ArrayList(pendingNativeHandlers.values)
        pendingNativeHandlers.clear()
        requests.forEach { pending ->
            if (pending.completed.compareAndSet(false, true)) {
                logError(pending.handlerName, code, message)
            }
        }
    }

    /** 线程安全地更新默认 Native 处理器。 */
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

    /** 通知调度器新页面开始加载，并传入该页面 URL 的来源白名单判定结果。 */
    internal fun onPageStarted(url: String?, allowed: Boolean) {
        BridgeCore.runOnUiThread { handlePageStarted(allowed) }
    }

    /**
     * 处理页面切换状态机：
     * - 递增 [pageGeneration]，重置 [isJSLoaded] 与 [injectionFailed]，更新 [bridgeAllowed]；
     * - 取消旧页面所有在途的 JS→Native 处理器；
     * - 若上一页已就绪，则立即以 `PAGE_CLOSED` 失败所有挂起出站请求；
     *   若尚处于冷启动/重定向阶段（未就绪），则将 [mStartupRequests] 重绑到新代次；
     * - 若新页面不在白名单内，立即以 `ORIGIN_NOT_ALLOWED` 失败全部挂起请求。
     */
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

    /** 脚本注入失败或超时回调：标记 [injectionFailed] 并失败所有排队中的请求。 */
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

    /**
     * Native→JS 统一下发入口：
     * 先检查销毁、来源拦截与注入失败三类快速失败条件，再序列化负载、登记回调表并进入队列或直接派发。
     */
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

    /** 若当前页 JS 尚未就绪则暂存到 [mStartupRequests]，否则立即通过 `evaluateJavascript` 派发。 */
    private fun queueMessage(message: JSRequest) {
        if (!isJSLoaded) {
            mStartupRequests.add(message)
        } else {
            dispatchMessage(message)
        }
    }

    /**
     * 将 [JSRequest] 或 [JSResponse] 序列化为 JSON，并使用 `JSONObject.quote` 转义为安全的 JS 字符串字面量，
     * 通过 `WebViewJavascriptBridge._dispatchMessage(...)` 投递给页面。
     */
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

    /**
     * 向 JS 回传 Native 处理结果或错误。
     * 注意：为兼容历史协议，当 `data == null` 且无 `error` 时，`mGson.toJson(null)` 会序列化为字符串 `"null"`。
     */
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

    /** 批量失败所有在途出站回调并清空启动队列（用于页面跳转、来源拦截、注入失败或销毁）。 */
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

    /** 严格读取 JSON 字符串字段；若字段存在但非基本类型则抛出异常。 */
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

    /**
     * 读取消息负载：基本类型直接取字符串，对象/数组/显式 `JsonNull` 转为 JSON 字符串
     *（保留历史协议：显式 `null` 表现为 `"null"`，缺省字段表现为 Kotlin `null`）。
     */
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

    /** 销毁调度器：标记终态、取消所有在途入站/出站请求并清空处理器表以释放引用。 */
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
