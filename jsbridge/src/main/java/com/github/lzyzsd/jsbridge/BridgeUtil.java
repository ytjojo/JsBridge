package com.github.lzyzsd.jsbridge;

import android.content.Context;
import android.util.Log;
import android.webkit.WebView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

@Deprecated
public class BridgeUtil {
    private static final String TAG = "BridgeUtil";

    public static final String JAVA_SCRIPT = "android_bridge_script.js";
    public static final String JAVASCRIPT_STR = "javascript:%s";

    public static void webViewLoadJs(WebView view, String url) {
        String js = "var newscript = document.createElement(\"script\");";
        js += "newscript.src=\"" + url + "\";";
        js += "document.scripts[0].parentNode.insertBefore(newscript,document.scripts[0]);";
        view.evaluateJavascript(js, null);
    }

    public static void webViewLoadLocalJs(WebView view, String path) {
        String jsContent = assetFile2Str(view.getContext(), path);
        if (jsContent != null) {
            view.evaluateJavascript(jsContent, null);
        }
    }

    public static String assetFile2Str(Context context, String path) {
        try (InputStream inputStream = context.getAssets().open(path);
             BufferedReader reader = new BufferedReader(
                 new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            StringBuilder content = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            return content.toString();
        } catch (IOException | RuntimeException exception) {
            Log.e(TAG, "Unable to read JavaScript asset: " + path, exception);
            return null;
        }
    }

    @Deprecated
    public static String getFunctionFromReturnUrl(String url) {
        return "";
    }

    @Deprecated
    public static String getDataFromReturnUrl(String url) {
        return "";
    }

    @Deprecated
    public static String parseFunctionName(String jsUrl) {
        return "";
    }
}
