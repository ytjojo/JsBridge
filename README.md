#JsBridge

-----

inspired and modified from [lzyzsd/JsBridge](https://github.com/lzyzsd/JsBridge) with some bugs fix and feature enhancement.

This project make a bridge between Java and JavaScript.

It provides safe and convenient way to call Java code from js and call js code from java.


## Usage

## JitPack.io

```groovy

```

## Use it in Java

add com.github.lzyzsd.jsbridge.BridgeWebView to your layout, it is inherited from WebView.

Local `file:///android_asset/` and `file:///android_res/` pages can use the bridge by default. HTTP(S) pages keep the legacy allow-all behavior unless origin filtering is explicitly enabled. To restrict bridge access, add each trusted origin before loading the page:

```java
webView.addAllowedBridgeOrigin("https://example.com");
webView.loadUrl("https://example.com/page");
```

Calling `addAllowedBridgeOrigin` or `setAllowedBridgeOrigins` enables origin filtering for `WebView` page loads and blocks bridge injection/dispatch on disallowed origins.

**Known security boundary:** Because `addJavascriptInterface` is exposed to all frames inside a `WebView`, this library does **not** support embedding untrusted cross-origin `<iframe>` elements inside an allowed page. Do not load untrusted third-party iframes on pages that have bridge access enabled.

### Register a Java handler function so that js can call

```java

    webView.registerHandler("submitFromWeb", new BridgeHandler() {
        @Override
        public void handler(String data, CallBackFunction function) {
            Log.i(TAG, "handler = submitFromWeb, data from web = " + data);
            function.onCallBack("submitFromWeb exe, response data from Java");
        }
    });

```

js can call this Java handler method "submitFromWeb" through:

```javascript

    WebViewJavascriptBridge.callHandler(
        'submitFromWeb'
        , {'param': str1}
        , function(responseData) {
            document.getElementById("show").innerHTML = "send get responseData from java, data = " + responseData
        }
    );

```

You can set a default handler in Java, so that js can send message to Java without assigned handlerName

```java

    webView.setDefaultHandler(new DefaultHandler());

```

```javascript

    window.WebViewJavascriptBridge.send(
        data
        , function(responseData) {
            document.getElementById("show").innerHTML = "repsonseData from java, data = " + responseData
        }
    );

```

### Register a JavaScript handler function so that Java can call

```javascript

    WebViewJavascriptBridge.registerHandler("functionInJs", function(data, responseCallback) {
        document.getElementById("show").innerHTML = ("data from Java: = " + data);
        var responseData = "Javascript Says Right back aka!";
        responseCallback(responseData);
    });

```

Java can call this js handler function "functionInJs" through:

```java

    webView.callHandler("functionInJs", new Gson().toJson(user), new CallBackFunction() {
        @Override
        public void onCallBack(String data) {

        }
    });

```
You can also define a default handler use init method, so that Java can send message to js without assigned handlerName

for example:

```javascript

    bridge.init(function(message, responseCallback) {
        console.log('JS got a message', message);
        var data = {
            'Javascript Responds': 'Wee!'
        };
        console.log('JS responding with', data);
        responseCallback(data);
    });

```

```java
    webView.send("hello");
```

will print 'JS got a message hello' and 'JS responding with' in webview console.

### Handle errors

JavaScript callbacks receive an optional second argument. It contains `code`, `message`, and `handlerName` when a handler is missing or throws an exception. Bridge callbacks have no elapsed-time timeout: they remain pending until a response arrives, the page navigates, the origin is rejected, or the WebView is destroyed.

```javascript
bridge.callHandler('submitFromWeb', {id: 1}, function(responseData, error) {
    if (error) {
        console.error(error.handlerName, error.code, error.message);
        return;
    }
    console.log(responseData);
});
```

Native callers can override `onError` to receive the same structured error. Existing implementations that only override `onCallBack` keep the legacy success-channel behavior and do not receive bridge errors as successful callback data.

```java
webView.callHandler("functionInJs", "data", new OnBridgeCallback() {
    @Override
    public void onCallBack(String data) {
        Log.i(TAG, data);
    }

    @Override
    public void onError(BridgeError error) {
        Log.e(TAG, error.handlerName + ": " + error.code + ": " + error.message);
    }
});
```

## Notice

This lib will inject a WebViewJavascriptBridge Object to window object.
So in your js, before use WebViewJavascriptBridge, you must detect if WebViewJavascriptBridge exist.
If WebViewJavascriptBridge does not exit, you can listen to WebViewJavascriptBridgeReady event, as the blow code shows:

```javascript

    if (window.WebViewJavascriptBridge) {
        //do your work here
    } else {
        document.addEventListener(
            'WebViewJavascriptBridgeReady'
            , function() {
                //do your work here
            },
            false
        );
    }

```

## Tests

Run all JavaScript contract tests and Android unit tests with:

```bash
./gradlew :jsbridge:testDebugUnitTest
```

The JavaScript tests require Node.js 18 or newer. Android unit tests use JUnit4 and Robolectric.

## License

This project is licensed under the terms of the MIT license.
