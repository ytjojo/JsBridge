package com.github.lzyzsd.jsbridge;

import android.webkit.ValueCallback;

/**
 * Native 与 WebView 之间双向桥接的核心抽象契约。
 *
 * <p>默认实现为 {@link com.github.lzyzsd.jsbridge.core.MessageDispatcher}，
 * 供 {@link AndroidJavascriptInterface} 与 {@link com.github.lzyzsd.jsbridge.core.BridgeInjector}
 * 解耦调用，同时也便于单元测试注入桩实现。</p>
 */
public interface WebViewJavascriptBridge {

	/** 向 JS 默认处理器发送单向消息（无需响应）。 */
	void sendToWeb(String data);

	/** 向 JS 默认处理器发送消息并等待响应。 */
	void sendToWeb(String data, OnBridgeCallback responseCallback);

	/** 通过 {@code String.format} 拼接后直接调用 {@code evaluateJavascript} 执行原生 JS 表达式。 */
	void sendWithFunctionToWeb(String function, ValueCallback<String> valueCallback, Object... values);

	/** 接收 JS 侧通过 {@code AndroidBridge.onResponseFromWeb} 回传的响应 JSON。 */
	void onResponseFromWeb(String data);

	/** 接收 JS 侧通过 {@code AndroidBridge.callFromWeb} 发起的调用请求 JSON。 */
	void callFromWeb(String data);

	/** 当前桥接实例或宿主 Activity 是否已销毁。 */
	boolean isDestory();

	/** 当前页面来源是否允许使用桥接（未销毁且通过 Origin 白名单校验）。 */
	default boolean isBridgeAllowed() {
		return !isDestory();
	}

	/** JS 桥接脚本注入并初始化完成后的就绪通知，触发启动队列冲刷。 */
	void onWebViewJavascriptBridgeReady();

}
