/**
 * JsBridge H5 侧运行时脚本（由 BridgeInjector 通过 evaluateJavascript 注入）。
 *
 * 核心职责：
 * 1. 在 window 上挂载 WebViewJavascriptBridge（支持 init / send / registerHandler / removeHandler / callHandler）；
 * 2. 维护 nativeCallJsHandlers（JS 处理器注册表）与 nativeReturnJsHandlers（一次性出站回调表）；
 * 3. 通过 window.AndroidBridge 单参数通道（callFromWeb / onResponseFromWeb）与 Native 交互；
 * 4. 隔离业务处理器和回调中的异常，将其转为结构化 error 对象（{code, message, handlerName}）透传；
 * 5. 执行预注册的 window.WVJBCallbacks 队列并派发 WebViewJavascriptBridgeReady DOM 事件。
 */
(function() {
    // 幂等保护：避免重复注入覆盖已注册的 handlers 或丢失正在等待响应的 callbacks
    if (window.WebViewJavascriptBridge &&
        (window.WebViewJavascriptBridge._scriptLoaded || window.WebViewJavascriptBridge.inited)) {
        return true;
    }

    /** Native→JS 具名处理器表（handlerName -> fn(data, responseCallback)）。 */
    var nativeCallJsHandlers = {};
    /** JS→Native 出站回调表（callbackId -> {callback, handlerName}），触发后立即删除。 */
    var nativeReturnJsHandlers = {};
    var uniqueId = 1;

    function createError(code, handlerName, message) {
        return {
            code: code,
            message: message || code,
            handlerName: handlerName || null
        };
    }

    function logError(handlerName, code, exception) {
        if (typeof console !== "undefined" && console.error) {
            console.error(
                "WebViewJavascriptBridge handlerName=" + (handlerName || "<default>") +
                " code=" + code,
                exception || ""
            );
        }
    }

    /** 统一调用原生 @JavascriptInterface 单参数方法，缺失时抛出异常交由上层收敛。 */
    function callNative(method, payload) {
        var nativeBridge = window.AndroidBridge;
        if (!nativeBridge || typeof nativeBridge[method] !== "function") {
            throw new Error("AndroidBridge." + method + " is unavailable");
        }
        nativeBridge[method](payload);
    }

    /** 从出站回调表中取出并移除条目，确保回调最多执行一次。 */
    function removeResponseCallback(callbackId) {
        var entry = nativeReturnJsHandlers[callbackId];
        if (!entry) {
            return null;
        }
        delete nativeReturnJsHandlers[callbackId];
        return entry;
    }

    function invokeResponseCallback(entry, responseData, error) {
        try {
            entry.callback(responseData, error || null);
        } catch (exception) {
            logError(entry.handlerName, "RESPONSE_CALLBACK_EXCEPTION", exception);
        }
    }

    function failResponseCallback(callbackId, error) {
        var entry = removeResponseCallback(callbackId);
        if (!entry) {
            return;
        }
        logError(entry.handlerName, error.code, error.message);
        invokeResponseCallback(entry, null, error);
    }

    function registerResponseCallback(handlerName, responseCallback) {
        var callbackId = "cb_" + (uniqueId++) + "_" + new Date().getTime();
        var entry = {
            callback: responseCallback,
            handlerName: handlerName
        };
        nativeReturnJsHandlers[callbackId] = entry;
        return callbackId;
    }

    /** 初始化默认处理器（幂等，重复调用返回 false）。 */
    function init(defaultHandler) {
        if (WebViewJavascriptBridge.inited) {
            console.log("WebViewJavascriptBridge.init called twice");
            return false;
        }
        WebViewJavascriptBridge.defaultHandler = defaultHandler;
        WebViewJavascriptBridge.inited = true;
        return true;
    }

    function registerHandler(handlerName, handler) {
        if (!handlerName || typeof handler !== "function") {
            logError(handlerName, "INVALID_HANDLER_REGISTRATION", "A function handler is required");
            return false;
        }
        nativeCallJsHandlers[handlerName] = handler;
        return true;
    }

    function removeHandler(handlerName) {
        delete nativeCallJsHandlers[handlerName];
    }

    /**
     * JS 调用 Native 具名处理器。
     * 支持省略 data 的两参数重载：callHandler(handlerName, responseCallback)。
     */
    function callHandler(handlerName, data, responseCallback) {
        if (arguments.length === 2 && typeof data === "function") {
            responseCallback = data;
            data = undefined;
        }
        if (!handlerName || typeof handlerName !== "string") {
            var invalidNameError = createError(
                "INVALID_HANDLER_NAME",
                handlerName,
                "handlerName must be a non-empty string"
            );
            logError(handlerName, invalidNameError.code, invalidNameError.message);
            if (typeof responseCallback === "function") {
                invokeResponseCallback({callback: responseCallback, handlerName: handlerName}, null, invalidNameError);
            }
            return false;
        }

        var message = {handlerName: handlerName, data: data};
        var callbackId = null;
        if (typeof responseCallback === "function") {
            callbackId = registerResponseCallback(handlerName, responseCallback);
            message.callbackId = callbackId;
        }
        try {
            callNative("callFromWeb", JSON.stringify(message));
            return true;
        } catch (exception) {
            if (callbackId) {
                failResponseCallback(callbackId, createError("NATIVE_CALL_FAILED", handlerName, String(exception)));
            } else {
                logError(handlerName, "NATIVE_CALL_FAILED", exception);
            }
            return false;
        }
    }

    function send(data, responseCallback) {
        return callHandler("send", data, responseCallback);
    }

    /**
     * 将 JS 处理器的响应或错误回传给 Native。
     * 若 responseData 序列化失败（例如循环引用），会自动降级发送 RESPONSE_SERIALIZATION_FAILED 错误。
     */
    function sendNativeResponse(callbackId, responseData, error, handlerName) {
        if (!callbackId) {
            return;
        }
        var response = {responseId: callbackId};
        if (error) {
            response.error = error;
        } else {
            response.responseData = responseData;
        }
        try {
            callNative("onResponseFromWeb", JSON.stringify(response));
        } catch (exception) {
            logError(handlerName, "RESPONSE_SERIALIZATION_FAILED", exception);
            if (!error) {
                var fallback = {
                    responseId: callbackId,
                    error: createError("RESPONSE_SERIALIZATION_FAILED", handlerName, String(exception))
                };
                try {
                    callNative("onResponseFromWeb", JSON.stringify(fallback));
                } catch (fallbackException) {
                    logError(handlerName, "NATIVE_RESPONSE_FAILED", fallbackException);
                }
            }
        }
    }

    /**
     * 处理来自 Native 的消息（分为两类）：
     * - 含 responseId：匹配并一次性触发 JS 侧出站回调；
     * - 否则为 Native→JS 请求：查找具名处理器（未命中时回退 defaultHandler），
     *   缺失时回传 HANDLER_NOT_FOUND，同步异常时回传 HANDLER_EXCEPTION，并拦截重复响应。
     */
    function dispatchMessage(messageJSON) {
        var message;
        try {
            message = JSON.parse(messageJSON);
        } catch (exception) {
            logError(null, "INVALID_NATIVE_MESSAGE", exception);
            return;
        }
        if (!message || typeof message !== "object") {
            logError(null, "INVALID_NATIVE_MESSAGE", "A JSON object is required");
            return;
        }

        if (message.responseId) {
            var entry = removeResponseCallback(message.responseId);
            if (!entry) {
                return;
            }
            invokeResponseCallback(entry, message.responseData, message.error || null);
            return;
        }

        var handlerName = message.handlerName;
        var callbackResponseId = message.callbackId;
        var responded = false;
        var responseCallback = function(responseData, error) {
            if (!callbackResponseId || responded) {
                if (responded) {
                    logError(handlerName, "DUPLICATE_RESPONSE", "The handler has already responded");
                }
                return;
            }
            responded = true;
            sendNativeResponse(callbackResponseId, responseData, error || null, handlerName);
        };

        var handler = handlerName ? nativeCallJsHandlers[handlerName] : WebViewJavascriptBridge.defaultHandler;
        if (typeof handler !== "function" && handlerName) {
            handler = WebViewJavascriptBridge.defaultHandler;
        }
        if (typeof handler !== "function") {
            var missingHandlerError = createError(
                "HANDLER_NOT_FOUND",
                handlerName,
                "No JavaScript handler registered for " + (handlerName || "<default>")
            );
            logError(handlerName, missingHandlerError.code, missingHandlerError.message);
            responseCallback(null, missingHandlerError);
            return;
        }

        try {
            handler(message.data, callbackResponseId ? responseCallback : undefined);
        } catch (exception) {
            logError(handlerName, "HANDLER_EXCEPTION", exception);
            responseCallback(null, createError("HANDLER_EXCEPTION", handlerName, String(exception)));
        }
    }

    // 通过 setTimeout 异步派发，避免 evaluateJavascript 调用栈内同步重入引发阻塞
    function _dispatchMessage(messageJSON) {
        setTimeout(function() {
            dispatchMessage(messageJSON);
        });
    }

    var WebViewJavascriptBridge = window.WebViewJavascriptBridge = {
        _scriptLoaded: true,
        inited: false,
        init: init,
        doSend: send,
        send: send,
        registerHandler: registerHandler,
        removeHandler: removeHandler,
        callHandler: callHandler,
        _dispatchMessage: _dispatchMessage,
        _handleMessageFromNative: _dispatchMessage
    };

    // 依次执行页面预注册的 WVJBCallbacks（单条异常隔离），再广播 Ready 事件
    var readyEvent = document.createEvent("Events");
    var jobs = Array.isArray(window.WVJBCallbacks) ? window.WVJBCallbacks : [];
    readyEvent.initEvent("WebViewJavascriptBridgeReady");
    readyEvent.bridge = WebViewJavascriptBridge;
    window.WVJBCallbacks = [];
    jobs.forEach(function(job) {
        try {
            job(WebViewJavascriptBridge);
        } catch (exception) {
            logError(null, "READY_CALLBACK_EXCEPTION", exception);
        }
    });
    document.dispatchEvent(readyEvent);
    // 返回 true 供 Native 侧 BridgeInjector 确认注入成功
    return true;
})();
