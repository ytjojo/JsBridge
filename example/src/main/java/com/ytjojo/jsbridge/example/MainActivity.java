package com.ytjojo.jsbridge.example;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.View.OnClickListener;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.github.lzyzsd.jsbridge.BridgeError;
import com.github.lzyzsd.jsbridge.BridgeHandler;
import com.github.lzyzsd.jsbridge.BridgeWebView;
import com.github.lzyzsd.jsbridge.OnBridgeCallback;
import com.github.lzyzsd.jsbridge.OnPageLoadListener;
import com.github.lzyzsd.jsbridge.core.BridgeCore;
import com.google.gson.Gson;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity implements OnClickListener {

    private static final String TAG = "JsBridgeDemo";
    private static final String LOCAL_URL = "file:///android_asset/demo.html";
    private static final String SECOND_PAGE_URL = "file:///android_asset/bridge_second.html";
    private static final int FILE_REQUEST_CODE = 1001;
    private static final int LARGE_PAYLOAD_SIZE = 128 * 1024;

    private final Gson gson = new Gson();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private BridgeWebView webView;
    private TextView nativeLog;
    private EditText originInput;
    private ValueCallback<Uri> mUploadMessage;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean startupBurstPending;
    private boolean destroyed;

    static class Location {
        String address;
    }

    static class User {
        String name;
        Location location;
        String testStr;
    }

    static class AsyncRequest {
        long delayMs;
    }

    static class NativeStressRun {
        final String name;
        final int expected;
        final Set<Integer> seen = new HashSet<>();
        final Set<Integer> duplicates = new HashSet<>();
        final Set<Integer> mismatched = new HashSet<>();
        int errors;

        NativeStressRun(String name, int expected) {
            this.name = name;
            this.expected = expected;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webView);
        nativeLog = findViewById(R.id.nativeLog);
        originInput = findViewById(R.id.originInput);
        webView.getSettings().setDomStorageEnabled(true);

        int[] buttonIds = {
                R.id.callJs, R.id.callJsDefault, R.id.callJsAsync,
                R.id.callJsBackground, R.id.callJsNull, R.id.callJsLarge,
                R.id.callJsMissing, R.id.callJsThrow, R.id.callJsTimeout,
                R.id.callJsDuplicate, R.id.callJsConcurrent, R.id.reloadPage,
                R.id.loadSecondPage, R.id.authorizeOrigin, R.id.loadCurrentOrigin,
                R.id.clearRemoteOrigins, R.id.callJsStartupBurst, R.id.clearNativeLog
        };
        for (int id : buttonIds) {
            findViewById(id).setOnClickListener(this);
        }

        webView.addOnPageLoadListener(new OnPageLoadListener() {
            @Override
            public void onPageFinished(@Nullable WebView view, @Nullable String url) {
                log("页面加载完成", String.valueOf(url));
            }

            @Override
            public void onPageStarted(@Nullable WebView view, @Nullable String url,
                                      @Nullable Bitmap favicon) {
                log("页面开始加载", String.valueOf(url));
                if (startupBurstPending && LOCAL_URL.equals(url)) {
                    startupBurstPending = false;
                    sendStartupQueueBurst();
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                log("WebView 加载错误", errorCode + " " + description + " " + failingUrl);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @SuppressWarnings("unused")
            public void openFileChooser(ValueCallback<Uri> uploadMsg, String acceptType,
                                        String capture) {
                openFileChooser(uploadMsg);
            }

            @SuppressWarnings("unused")
            public void openFileChooser(ValueCallback<Uri> uploadMsg, String acceptType) {
                openFileChooser(uploadMsg);
            }

            public void openFileChooser(ValueCallback<Uri> uploadMsg) {
                if (mUploadMessage != null) {
                    mUploadMessage.onReceiveValue(null);
                }
                mUploadMessage = uploadMsg;
                pickFile();
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                             ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;
                Intent intent;
                try {
                    intent = fileChooserParams == null
                            ? new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                            : fileChooserParams.createIntent();
                    startActivityForResult(intent, FILE_REQUEST_CODE);
                    log("文件选择", "已打开系统选择器，取消也应恢复后续选择能力");
                    return true;
                } catch (Exception exception) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                    MainActivity.this.filePathCallback = null;
                    log("文件选择错误", exception.toString());
                    return false;
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                log("页面标题", title);
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress == 100) {
                    log("页面进度", "100%");
                }
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                Log.i(TAG, "WebConsole: " + consoleMessage.message());
                return false;
            }
        });

        registerHandlers();
        clearRemoteOrigins();
        webView.loadUrl(LOCAL_URL);
        webView.callHandler("js.echo", createUserJson("冷启动队列"),
                callback("启动队列 Native→JS"));
        webView.getMessageDispatcher().sendToWeb("冷启动默认消息",
                callback("启动队列默认消息"));
        log("Demo 就绪", "双向回调均无时间限制；页面跳转或销毁仍会清理等待中的回调");
    }

    private void registerHandlers() {
        webView.registerHandler("submitFromWeb", (data, function) -> {
            log("submitFromWeb", formatPayload(data));
            function.onCallBack("submitFromWeb 响应：中文 from Java");
        });
        BridgeHandler defaultHandler = (data, function) -> {
            log("默认 send", formatPayload(data));
            function.onCallBack(createUserJson("默认 Handler 响应"));
        };
        webView.setDefaultHandler(defaultHandler);
        webView.registerHandler("native.default", defaultHandler);
        webView.registerHandler("native.echo", (data, function) -> {
            log("native.echo", formatPayload(data));
            function.onCallBack(data);
        });
        webView.registerHandler("native.sync", (data, function) ->
                function.onCallBack("native.sync 同步响应：" + data));
        webView.registerHandler("native.async", (data, function) -> {
            long delayMs = readDelay(data);
            log("native.async", delayMs + "ms 后响应，期间可刷新或跳转验证 PAGE_CLOSED");
            mainHandler.postDelayed(() -> function.onCallBack("native.async 延迟响应：" + data), delayMs);
        });
        webView.registerHandler("native.background", (data, function) -> {
            Thread thread = new Thread(() -> {
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                function.onCallBack("native.background 子线程响应：" + data);
            }, "jsbridge-demo-native");
            thread.start();
        });
        webView.registerHandler("native.noCallback", (data, function) ->
                log("native.noCallback", "仅收到单向消息：" + formatPayload(data)));
        webView.registerHandler("native.throw", (data, function) -> {
            throw new IllegalStateException("Demo Native 主动异常");
        });
        webView.registerHandler("native.error", (data, function) ->
                function.onError(new BridgeError(
                        "DEMO_NATIVE_ERROR", "Native 主动返回结构化错误", "native.error")));
        webView.registerHandler("native.timeout", (data, function) ->
                log("native.timeout", "已收到请求，故意不回调；不应出现时间超时，可通过跳转或销毁清理"));
        webView.registerHandler("native.duplicate", (data, function) -> {
            function.onCallBack("第一次响应，应被 JS 接受");
            function.onCallBack("第二次响应，应被拒绝并记录 DUPLICATE_RESPONSE");
        });
        webView.registerHandler("native.large", (data, function) -> {
            String payload = largePayload();
            log("native.large", payloadSummary(payload));
            function.onCallBack(payload);
        });
        registerProbeHandler();
        webView.registerHandler("native.unregisterProbe", (data, function) -> {
            webView.unregisterHandler("native.registerProbe");
            function.onCallBack("native.registerProbe 已注销，下一次调用应回退默认 Handler");
        });
        webView.registerHandler("native.restoreProbe", (data, function) -> {
            registerProbeHandler();
            function.onCallBack("native.registerProbe 已恢复");
        });
        webView.registerHandler("native.overrideProbe", (data, function) ->
                function.onCallBack("覆盖前版本 v1"));
        webView.registerHandler("native.applyOverride", (data, function) -> {
            webView.registerHandler("native.overrideProbe", (overrideData, overrideCallback) ->
                    overrideCallback.onCallBack("覆盖后版本 v2"));
            function.onCallBack("native.overrideProbe 已覆盖为 v2");
        });
    }

    private void registerProbeHandler() {
        webView.registerHandler("native.registerProbe", (data, function) ->
                function.onCallBack("native.registerProbe 可用：" + data));
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.callJs) {
            webView.callHandler("js.echo", createUserJson("Native 对象"),
                    callback("Native→JS 对象"));
        } else if (id == R.id.callJsDefault) {
            webView.getMessageDispatcher().sendToWeb("Native 默认消息",
                    callback("Native→JS 默认消息"));
        } else if (id == R.id.callJsAsync) {
            webView.callHandler("js.async", "500", callback("Native→JS 异步"));
        } else if (id == R.id.callJsBackground) {
            new Thread(() -> webView.callHandler("js.echo", "来自 Native 子线程",
                    callback("Native 子线程→JS")), "jsbridge-demo-call").start();
        } else if (id == R.id.callJsNull) {
            webView.callHandler("js.echo", null, callback("Native→JS null"));
        } else if (id == R.id.callJsLarge) {
            String payload = largePayload();
            log("Native→JS 大数据发送", payloadSummary(payload));
            webView.callHandler("js.large", payload, callback("Native→JS 大数据"));
        } else if (id == R.id.callJsMissing) {
            webView.callHandler("js.missing", "missing", callback("JS Handler 缺失回退默认"));
        } else if (id == R.id.callJsThrow) {
            webView.callHandler("js.throw", "throw", callback("JS Handler 异常"));
        } else if (id == R.id.callJsTimeout) {
            webView.callHandler("js.timeout", "no-response", callback("JS Handler 不回调"));
        } else if (id == R.id.callJsDuplicate) {
            webView.callHandler("js.duplicate", "duplicate", callback("JS 重复回调"));
        } else if (id == R.id.callJsConcurrent) {
            NativeStressRun stressRun = new NativeStressRun("Native→JS 并发", 50);
            for (int i = 0; i < 50; i++) {
                webView.callHandler("js.async", String.valueOf(i),
                        stressCallback(stressRun, i, "id=" + i + " ", false));
            }
            scheduleStressSummary(stressRun);
            log("Native→JS 并发", "已发送 50 个请求，JS 将乱序响应");
        } else if (id == R.id.reloadPage) {
            webView.reload();
        } else if (id == R.id.loadSecondPage) {
            webView.loadUrl(SECOND_PAGE_URL);
        } else if (id == R.id.authorizeOrigin) {
            authorizeOrigin();
        } else if (id == R.id.loadCurrentOrigin) {
            loadCurrentOrigin();
        } else if (id == R.id.clearRemoteOrigins) {
            clearRemoteOrigins();
        } else if (id == R.id.callJsStartupBurst) {
            startupBurstPending = true;
            log("启动队列压力", "重新加载本地页面，onPageStarted 后发送 105 条请求，预期全部保留并执行");
            webView.loadUrl(LOCAL_URL);
        } else if (id == R.id.clearNativeLog) {
            nativeLog.setText("");
        }
    }

    private void sendStartupQueueBurst() {
        NativeStressRun stressRun = new NativeStressRun("启动队列", 105);
        for (int i = 0; i < 105; i++) {
            webView.callHandler("js.echo", "startup-" + i,
                    stressCallback(stressRun, i, "startup-" + i, true));
        }
        scheduleStressSummary(stressRun);
    }

    private OnBridgeCallback stressCallback(NativeStressRun stressRun, int id,
                                            String expectedResponse, boolean exactMatch) {
        return new OnBridgeCallback() {
            @Override
            public void onCallBack(String data) {
                if (!recordStressId(stressRun, id)) {
                    return;
                }
                boolean matches = exactMatch
                        ? expectedResponse.equals(data)
                        : data != null && data.contains(expectedResponse);
                if (!matches) {
                    stressRun.mismatched.add(id);
                }
                log(stressRun.name + "[" + id + "]" + (matches ? " 成功" : " 响应 ID 不匹配"),
                        formatPayload(data));
            }

            @Override
            public void onError(BridgeError error) {
                if (!recordStressId(stressRun, id)) {
                    return;
                }
                stressRun.errors++;
                log(stressRun.name + "[" + id + "] 错误", error.code + " handler="
                        + error.handlerName + " message=" + error.message);
            }
        };
    }

    private boolean recordStressId(NativeStressRun stressRun, int id) {
        if (!stressRun.seen.add(id)) {
            stressRun.duplicates.add(id);
            log(stressRun.name + "[" + id + "]", "检测到重复回调");
            return false;
        }
        return true;
    }

    private void scheduleStressSummary(NativeStressRun stressRun) {
        mainHandler.postDelayed(() -> summarizeStressRun(stressRun), 4000L);
    }

    private void summarizeStressRun(NativeStressRun stressRun) {
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < stressRun.expected; i++) {
            if (!stressRun.seen.contains(i)) {
                missing.add(i);
            }
        }
        log(stressRun.name + " 汇总", "expected=" + stressRun.expected
                + " unique=" + stressRun.seen.size() + " errors=" + stressRun.errors
                + " duplicates=" + stressRun.duplicates + " mismatched=" + stressRun.mismatched
                + " missing=" + missing);
    }

    private OnBridgeCallback callback(String scenario) {
        return new OnBridgeCallback() {
            @Override
            public void onCallBack(String data) {
                log(scenario + " 成功", formatPayload(data));
            }

            @Override
            public void onError(BridgeError error) {
                log(scenario + " 错误", error.code + " handler=" + error.handlerName
                        + " message=" + error.message);
            }
        };
    }

    private void log(String scenario, String result) {
        String message = scenario + " | " + result;
        Log.i(TAG, message);
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> log(scenario, result));
            return;
        }
        if (destroyed || nativeLog == null) {
            return;
        }
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        CharSequence previous = nativeLog.getText();
        if (previous.length() > 30000) {
            previous = previous.subSequence(previous.length() - 20000, previous.length());
        }
        nativeLog.setText(previous + "\n" + time + " " + message);
    }

    private void authorizeOrigin() {
        String url = readOriginUrl();
        if (url == null) {
            return;
        }
        webView.addAllowedBridgeOrigin(url);
        log("来源授权", "已授权 " + url + "；授权不会自动加载，可修改 scheme/host/port 后点仅加载 URL");
    }

    private void loadCurrentOrigin() {
        String url = readOriginUrl();
        if (url == null) {
            return;
        }
        log("来源加载", "保留现有白名单加载 " + url
                + "；加载后点 N→J 对象，未出现 ORIGIN_NOT_ALLOWED 即表示来源已放行");
        webView.loadUrl(url);
    }

    private void clearRemoteOrigins() {
        Set<String> localOrigins = new HashSet<>();
        localOrigins.add("file:///android_asset/");
        localOrigins.add("file:///android_res/");
        webView.setAllowedBridgeOrigins(localOrigins);
        log("来源授权", "已清除全部远程授权，仅保留本地 asset/res");
    }

    private String readOriginUrl() {
        String url = originInput.getText().toString().trim();
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (uri.getHost() == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            log("来源测试", "请输入有效的 HTTP(S) URL");
            return null;
        }
        return url;
    }

    private long readDelay(String data) {
        if (data == null || data.trim().isEmpty()) {
            return 1500L;
        }
        try {
            AsyncRequest request = gson.fromJson(data, AsyncRequest.class);
            if (request != null && request.delayMs >= 0 && request.delayMs <= 2800) {
                return request.delayMs;
            }
        } catch (Exception ignored) {
        }
        return 1500L;
    }

    private String createUserJson(String prefix) {
        Location location = new Location();
        location.address = "SDU";
        User user = new User();
        user.location = location;
        user.name = prefix + "：大头鬼😀";
        user.testStr = "引号\" 换行\nHTML <b>应保持文本</b>";
        return gson.toJson(user);
    }

    private String largePayload() {
        StringBuilder builder = new StringBuilder(LARGE_PAYLOAD_SIZE);
        String block = "0123456789abcdefghijklmnopqrstuvwxyz中文😀";
        while (builder.length() < LARGE_PAYLOAD_SIZE) {
            builder.append(block);
        }
        return builder.substring(0, LARGE_PAYLOAD_SIZE);
    }

    private int checksum(String value) {
        int hash = 0;
        for (int i = 0; i < value.length(); i++) {
            hash = 31 * hash + value.charAt(i);
        }
        return hash;
    }

    private String payloadSummary(String payload) {
        if (payload == null) {
            return "null";
        }
        if (payload.length() <= 500) {
            return payload;
        }
        return "length=" + payload.length() + " checksum=" + checksum(payload)
                + " prefix=" + payload.substring(0, 80);
    }

    private String formatPayload(String payload) {
        if (payload == null) {
            return "type=null";
        }
        return "type=String raw=" + payloadSummary(payload);
    }

    public void pickFile() {
        Intent chooserIntent = new Intent(Intent.ACTION_GET_CONTENT);
        chooserIntent.setType("image/*");
        startActivityForResult(chooserIntent, FILE_REQUEST_CODE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        super.onActivityResult(requestCode, resultCode, intent);
        if (requestCode != FILE_REQUEST_CODE) {
            return;
        }
        if (filePathCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams.parseResult(resultCode, intent);
            filePathCallback.onReceiveValue(result);
            filePathCallback = null;
            log("文件选择", result == null ? "已取消或无文件" : "返回 " + result.length + " 个文件");
        }
        if (mUploadMessage != null) {
            Uri result = intent == null || resultCode != RESULT_OK ? null : intent.getData();
            mUploadMessage.onReceiveValue(result);
            mUploadMessage = null;
            log("旧版文件选择", result == null ? "已取消" : result.toString());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            BridgeCore.onResume(webView);
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            BridgeCore.onPause(webView);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        if (mUploadMessage != null) {
            mUploadMessage.onReceiveValue(null);
            mUploadMessage = null;
        }
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (webView != null) {
            BridgeCore.onDestroy(webView);
        }
        super.onDestroy();
    }
}
