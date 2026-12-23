package com.github.lzyzsd.jsbridge

import android.os.Looper
import android.webkit.WebSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BridgeWebViewTest {

    private lateinit var webView: BridgeWebView

    @Before
    fun setUp() {
        webView = BridgeWebView(RuntimeEnvironment.getApplication())
    }

    @Test
    fun pagesAllowLegacyBridgeByDefault() {
        assertTrue(webView.isBridgeOriginAllowed("file:///android_asset/demo.html"))
        assertTrue(webView.isBridgeOriginAllowed("file:///android_res/raw/demo.html"))
        assertTrue(webView.isBridgeOriginAllowed("file:///sdcard/demo.html"))
        assertTrue(webView.isBridgeOriginAllowed("https://example.com/page"))
        assertTrue(webView.isBridgeOriginAllowed("data:text/html,legacy"))
        assertTrue(webView.isBridgeOriginAllowed("about:blank"))
    }

    @Test
    fun remoteOriginUsesSchemeHostAndEffectivePortWhenFilteringIsEnabled() {
        webView.addAllowedBridgeOrigin("https://example.com")

        assertTrue(webView.isBridgeOriginAllowed("https://example.com/page"))
        assertTrue(webView.isBridgeOriginAllowed("https://example.com:443/page"))
        assertFalse(webView.isBridgeOriginAllowed("http://example.com/page"))
        assertFalse(webView.isBridgeOriginAllowed("https://example.com:444/page"))
        assertFalse(webView.isBridgeOriginAllowed("https://sub.example.com/page"))
        assertTrue(webView.isBridgeOriginAllowed("file:///android_asset/demo.html"))
    }

    @Test
    fun fileOriginRejectsPathTraversalWhenFilteringIsEnabled() {
        webView.setAllowedBridgeOrigins(setOf("file:///android_asset/"))

        assertTrue(webView.isBridgeOriginAllowed("file:///android_asset/demo.html"))
        assertFalse(webView.isBridgeOriginAllowed("file:///android_asset/../secret.html"))
        assertFalse(webView.isBridgeOriginAllowed("file:///android_asset/%2e%2e/secret.html"))
    }

    @Test
    fun settingOriginsReplacesPreviousRules() {
        webView.setAllowedBridgeOrigins(setOf("https://allowed.example"))

        assertTrue(webView.isBridgeOriginAllowed("https://allowed.example/index.html"))
        assertFalse(webView.isBridgeOriginAllowed("https://other.example/index.html"))
        assertFalse(webView.isBridgeOriginAllowed("file:///android_asset/demo.html"))
    }

    @Test
    fun eachPageAdvancesPageGeneration() {
        webView.onPageStarted(webView, "file:///android_asset/first.html", null)
        val firstGeneration = webView.messageDispatcher.currentPageGeneration()

        webView.onPageStarted(webView, "file:///android_asset/second.html", null)
        val secondGeneration = webView.messageDispatcher.currentPageGeneration()

        assertNotEquals(firstGeneration, secondGeneration)
        assertTrue(secondGeneration > firstGeneration)
    }

    @Test
    fun defaultHandlerCanBeUpdatedFromBackgroundThread() {
        val handler = DefaultHandler()
        val thread = Thread { webView.setDefaultHandler(handler) }

        thread.start()
        thread.join()
        shadowOf(Looper.getMainLooper()).idle()

        assertSame(handler, webView.messageDispatcher.defaultHandler)
    }

    @Test
    fun cacheUsesDefaultModeWithoutClearingGlobalCache() {
        var clearCacheCalled = false
        val trackedWebView = object : BridgeWebView(RuntimeEnvironment.getApplication()) {
            override fun clearCache(includeDiskFiles: Boolean) {
                clearCacheCalled = true
                super.clearCache(includeDiskFiles)
            }
        }
        assertEquals(WebSettings.LOAD_DEFAULT, trackedWebView.settings.cacheMode)
        assertFalse(clearCacheCalled)
    }
}
