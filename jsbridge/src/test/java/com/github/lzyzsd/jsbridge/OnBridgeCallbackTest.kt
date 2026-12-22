package com.github.lzyzsd.jsbridge

import org.junit.Assert.assertTrue
import org.junit.Test

class OnBridgeCallbackTest {

    @Test
    fun legacyCallbackDoesNotReceiveErrorsOnSuccessChannel() {
        val received = ArrayList<String>()
        val callback = object : OnBridgeCallback {
            override fun onCallBack(data: String) {
                received.add(data)
            }
        }

        callback.onError(BridgeError("HANDLER_EXCEPTION", "boom", "legacyMethod"))

        assertTrue(received.isEmpty())
    }
}
