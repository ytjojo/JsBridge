(function() {
    if (window.WebViewJavascriptBridge &&
        (window.WebViewJavascriptBridge._scriptLoaded || window.WebViewJavascriptBridge.inited)) {
        return true;
    }

    var nativeCallJsHandlers = {};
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

    function callNative(method, payload) {
        var nativeBridge = window.AndroidBridge;
        if (!nativeBridge || typeof nativeBridge[method] !== "function") {
            throw new Error("AndroidBridge." + method + " is unavailable");
        }
        nativeBridge[method](payload);
    }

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

    function callHandler(handlerName, data, responseCallback) {
        if (arguments.length === 2 && typeof data === "function") {
            responseCallback = data;
            data = null;
        }
        if (typeof data === "undefined") {
            data = null;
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
            handler(message.data, responseCallback);
        } catch (exception) {
            logError(handlerName, "HANDLER_EXCEPTION", exception);
            responseCallback(null, createError("HANDLER_EXCEPTION", handlerName, String(exception)));
        }
    }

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
    return true;
})();
