package com.github.lzyzsd.jsbridge;

import com.google.gson.Gson;

public class BridgeError {
    private static final Gson GSON = new Gson();

    public String code;
    public String message;
    public String handlerName;

    public BridgeError() {
    }

    public BridgeError(String code, String message, String handlerName) {
        this.code = code;
        this.message = message;
        this.handlerName = handlerName;
    }

    public String toJson() {
        return GSON.toJson(this);
    }
}
