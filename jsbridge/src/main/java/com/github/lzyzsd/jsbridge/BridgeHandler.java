package com.github.lzyzsd.jsbridge;

/**
 * Native 侧用于响应 JS 调用的处理器接口。
 *
 * <p>默认在主线程被 {@link com.github.lzyzsd.jsbridge.core.MessageDispatcher} 调用；
 * 业务方可在子线程异步回调 {@code function.onCallBack(...)} 或 {@code function.onError(...)}，
 * 调度器会自动切回主线程并保证同一请求最多响应一次。</p>
 */
public interface BridgeHandler {

	/**
	 * 处理来自 JS 的消息。
	 *
	 * @param data     JS 传入的数据（对象/数组为 JSON 字符串，显式 null 为 "null"）
	 * @param function 一次性回包回调；若 JS 调用未传回调则调用不会向对端发送消息
	 */
	void handler(String data, OnBridgeCallback function);

}
