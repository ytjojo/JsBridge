package com.github.lzyzsd.jsbridge

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.AttributeSet
import android.webkit.*
import com.github.lzyzsd.jsbridge.core.BridgeCore
import com.github.lzyzsd.jsbridge.core.BridgeCore.isDebug
import com.github.lzyzsd.jsbridge.core.BridgeInjector
import com.github.lzyzsd.jsbridge.core.MessageDispatcher
import java.lang.ref.WeakReference

/**
 * 集成 JsBridge 双向通信能力的 WebView 门面类。
 *
 * <h3>内部组件协作</h3>
 * <ul>
 *   <li>[BridgeWebViewClient] / [BridgeWebChromeClient]：拦截页面生命周期与加载进度，优先更新桥接状态后再转发给外部 Client。</li>
 *   <li>[AndroidJavascriptInterface]：注册为 {@code window.AndroidBridge}，承接 JS → Native 入口并执行来源校验。</li>
 *   <li>[BridgeInjector]：在加载进度达到 75% 或页面完成时注入 {@code android_bridge_script.js}。</li>
 *   <li>[MessageDispatcher]：负责双向消息路由、启动队列、回调表与页面代次（{@code pageGeneration}）隔离。</li>
 * </ul>
 *
 * <h3>安全边界</h3>
 * <p>默认保持兼容模式（允许所有来源）；调用 [addAllowedBridgeOrigin] 或 [setAllowedBridgeOrigins] 后启用 Origin 白名单校验。
 * 由于 {@code addJavascriptInterface} 对 WebView 内所有 frame 可见，不支持在受信任页面中内嵌不可信的跨域 {@code <iframe>}。</p>
 */
@SuppressLint("SetJavaScriptEnabled")
open class BridgeWebView : WebView, IWebViewInterface {
    private var mWebViewClient: BridgeWebViewClient? = null
    private var mChromeClient: BridgeWebChromeClient? = null

    private val mOnPageLoadListeners = ArrayList<OnPageLoadListener>()

    private val mFixOnProgressChangedListeners = ArrayList<OnProgressChangedListener>()
    private val mOnReceiveTitleListeners = ArrayList<OnReceiveTitleListener>()

    private val mOnScrollChangedListeners = ArrayList<OnScrollChangedListener>()

    /** 是否已显式启用 Origin 白名单过滤；默认 false 以保持历史兼容。 */
    private var bridgeOriginFilterEnabled = false

    /** 允许使用桥接的 Origin 集合（默认预置本地 asset 与 res 前缀）。 */
    private val allowedBridgeOrigins = HashSet<String>().apply {
        add(DEFAULT_ASSET_URL_PREFIX)
        add(DEFAULT_RES_URL_PREFIX)
    }

    var mOnShowFileChooserListener: OnShowFileChooserListener? = null

    val bridgeInjector by lazy {
        BridgeInjector(this)
    }

    val messageDispatcher by lazy {
        MessageDispatcher(this)
    }

    private val mActivity by lazy {
        context2Activity(context)
    }

    constructor(context: Context?, attrs: AttributeSet?) : super(
        context!!, attrs
    ) {
        init()
    }

    constructor(context: Context?, attrs: AttributeSet?, defStyle: Int) : super(
        context!!, attrs, defStyle
    ) {
        init()
    }

    constructor(context: Context?) : super(context!!) {
        init()
    }

    private fun init() {
        val applicationInfo: ApplicationInfo = context.getApplicationInfo()
        BridgeCore.isDebugByApplicationInfo = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        clearCache(true)
        settings.useWideViewPort = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.javaScriptEnabled = true
        //        mContent.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        settings.javaScriptCanOpenWindowsAutomatically = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && isDebug) {
            setWebContentsDebuggingEnabled(true)
        }
        mWebViewClient = BridgeWebViewClient(this)
        mChromeClient = BridgeWebChromeClient(this)
        this.addJavascriptInterface(
            AndroidJavascriptInterface(messageDispatcher),
            "AndroidBridge"
        )
        super.setWebViewClient(mWebViewClient!!)
        super.setWebChromeClient(mChromeClient!!)
    }

    override fun setWebViewClient(client: WebViewClient) {
        mWebViewClient!!.setWebViewClient(client)
    }

    override fun setWebChromeClient(client: WebChromeClient?) {
        mChromeClient!!.setWebChromeClient(client)
    }

    /**
     * call javascript registered handler
     * 调用javascript处理程序注册
     *
     * @param handlerName handlerName
     * @param data        data
     * @param callBack    OnBridgeCallback
     */
    override fun callHandler(handlerName: String, data: Any?, callBack: OnBridgeCallback?) {
        messageDispatcher.callHandler(handlerName, data, callBack)
    }

    /**
     * register handler,so that javascript can call it
     * 注册处理程序,以便javascript调用它
     *
     * @param handlerName handlerName
     * @param handler     BridgeHandler
     */
    override fun registerHandler(handlerName: String, handler: BridgeHandler) {
        messageDispatcher.registerHandler(handlerName, handler)
    }


    /**
     * unregister handler
     *
     * @param handlerName
     */
    override fun unregisterHandler(handlerName: String) {
        messageDispatcher.unregisterHandler(handlerName)
    }

    fun setDefaultHandler(handler: BridgeHandler) {
        messageDispatcher.updateDefaultHandler(handler)
    }

    /**
     * 替换允许使用桥接的 Origin 白名单并开启过滤模式。
     * 仅接受 `file:///android_asset/`、`file:///android_res/` 以及规范化的 `http(s)://host:port`。
     */
    fun setAllowedBridgeOrigins(origins: Set<String>) {
        BridgeCore.runOnUiThread {
            bridgeOriginFilterEnabled = true
            allowedBridgeOrigins.clear()
            origins.forEach { origin ->
                normalizeBridgeOrigin(origin)?.let { allowedBridgeOrigins.add(it) }
            }
        }
    }

    /** 追加单个受信任 Origin 到白名单并开启过滤模式（保留默认本地 asset/res 白名单）。 */
    fun addAllowedBridgeOrigin(origin: String) {
        BridgeCore.runOnUiThread {
            bridgeOriginFilterEnabled = true
            normalizeBridgeOrigin(origin)?.let { allowedBridgeOrigins.add(it) }
        }
    }

    /**
     * 判定指定页面 URL 是否允许使用桥接。
     * 未开启过滤时直接放行；开启后对 `file:///` 执行防路径穿越前缀匹配，对 HTTP(S) 按 `scheme://host:effectivePort` 精确匹配。
     */
    internal fun isBridgeOriginAllowed(url: String?): Boolean {
        if (!bridgeOriginFilterEnabled) {
            return true
        }
        if (url.isNullOrEmpty()) {
            return false
        }
        if (allowedBridgeOrigins.any { it.startsWith("file:///") && isSafeFilePrefixMatch(url, it) }) {
            return true
        }
        val origin = normalizeBridgeOrigin(url) ?: return false
        return allowedBridgeOrigins.contains(origin)
    }

    /** 校验本地文件 URL 前缀并拦截 `..`、`%2e%2e` 与反斜杠，防止路径穿越绕过白名单。 */
    private fun isSafeFilePrefixMatch(url: String, prefix: String): Boolean {
        if (!url.startsWith(prefix)) {
            return false
        }
        val lower = url.lowercase()
        return !lower.contains("..") && !lower.contains("%2e%2e") && !lower.contains("\\")
    }

    /** 将 URL 规范化为小写 `scheme://host:effectivePort`（https 默认 443，http 默认 80）；非法协议返回 null。 */
    private fun normalizeBridgeOrigin(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.startsWith(DEFAULT_ASSET_URL_PREFIX) || trimmed.startsWith(DEFAULT_RES_URL_PREFIX)) {
            return if (trimmed == DEFAULT_ASSET_URL_PREFIX || trimmed == DEFAULT_RES_URL_PREFIX) {
                trimmed
            } else {
                null
            }
        }
        val uri = try {
            Uri.parse(trimmed)
        } catch (exception: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") {
            return null
        }
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port >= 0) uri.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        bridgeInjector.onProgressChanged(view, newProgress)

    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        // 先更新调度器的页面代次与来源权限，再重置注入器状态，保证后续进度回调读到一致状态
        messageDispatcher.onPageStarted(url, isBridgeOriginAllowed(url))
        bridgeInjector.onPageStarted(view, url, favicon)
        mOnPageLoadListeners.forEach {
            it.onPageStarted(view, url, favicon)
        }
        view?.settings?.blockNetworkImage = true
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        bridgeInjector.onPageFinished(view, url)

        mOnPageLoadListeners.forEach {
            it.onPageFinished(view, url)
        }
        view?.settings?.blockNetworkImage = false
    }

    override fun onReceivedTitle(view: WebView, title: String) {
        mOnReceiveTitleListeners.forEach {
            it.onReceivedTitle(view, title)
        }
    }

    override fun activity(): Activity? {
        return mActivity
    }

    /** 销毁 WebView：取消注入与在途桥接回调、移除原生接口并清空全部监听器避免引用泄漏。 */
    override fun destroy() {
        bridgeInjector.onDestroy()
        messageDispatcher.onDestory()
        removeJavascriptInterface("AndroidBridge")
        mOnReceiveTitleListeners.clear()
        mOnPageLoadListeners.clear()
        mFixOnProgressChangedListeners.clear()
        mOnScrollChangedListeners.clear()
        mOnShowFileChooserListener = null
        super.destroy()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        mOnScrollChangedListeners.forEach {
            it.onScrollChanged(this,l,t,oldl,oldt)
        }
    }

    companion object {
        private const val DEFAULT_ASSET_URL_PREFIX = "file:///android_asset/"
        private const val DEFAULT_RES_URL_PREFIX = "file:///android_res/"

        fun context2Activity(context: Context?): Activity? {
            var context = context
            while (context != null) {
                if (context is Activity) {
                    return context
                }
                val activity = getActivityFromDecorContext(context)
                if (activity != null) return activity
                context = if (context is ContextWrapper) {
                    context.baseContext
                } else {
                    break
                }
            }
            return null
        }

        private fun getActivityFromDecorContext(context: Context?): Activity? {
            if (context == null) return null
            if (context.javaClass.name == "com.android.internal.policy.DecorContext") {
                try {
                    val mActivityContextField =
                        context.javaClass.getDeclaredField("mActivityContext")
                    mActivityContextField.isAccessible = true
                    return (mActivityContextField[context] as WeakReference<Activity?>).get()
                } catch (ignore: Exception) {
                }
            }
            return null
        }
    }

    fun addOnPageLoadListener(l: OnPageLoadListener) {
        mOnPageLoadListeners.add(l)
    }
    fun removeOnPageLoadListener(l: OnPageLoadListener) {
        mOnPageLoadListeners.remove(l)
    }

    fun addOnScrollChangedListener(l: OnScrollChangedListener) {
        mOnScrollChangedListeners.add(l)
    }
    fun removeOnScrollChangedListener(l: OnScrollChangedListener) {
        mOnScrollChangedListeners.remove(l)
    }
    fun addOnProgressChangedListener(l: OnProgressChangedListener) {
        mFixOnProgressChangedListeners.add(l)
    }

    fun removeOnProgressChangedListener(l: OnProgressChangedListener) {
        mFixOnProgressChangedListeners.remove(l)
    }




    fun getFixProgressListeners(): ArrayList<OnProgressChangedListener> {
        return mFixOnProgressChangedListeners
    }

    fun addOnReceiveTitleListener(l: OnReceiveTitleListener) {
        mOnReceiveTitleListeners.add(l)
    }


    fun removeOnReceiveTitleListener(l: OnReceiveTitleListener) {
        mOnReceiveTitleListeners.remove(l)
    }
}

interface OnPageLoadListener {

    fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?)


    fun onPageFinished(view: WebView?, url: String?)


}

interface OnScrollChangedListener {


    fun onScrollChanged(view: WebView, left: Int, top: Int, oldLeft: Int, oldTop: Int)

}

interface OnProgressChangedListener {
    fun onProgressChanged(view: WebView, newProgress: Int)
}

interface OnReceiveTitleListener {
    fun onReceivedTitle(view: WebView, title: String)
}

interface OnShowFileChooserListener {
    fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ): Boolean
}
