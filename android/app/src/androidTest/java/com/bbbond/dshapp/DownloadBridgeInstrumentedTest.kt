package com.bbbond.dshapp

import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.web.BlobDownload
import com.bbbond.dshapp.web.BlobDownloadBridge
import com.bbbond.dshapp.web.BlobDownloadMessage
import com.bbbond.dshapp.web.PendingBlobDownload
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class DownloadBridgeInstrumentedTest {
    private lateinit var trusted: StubHttpServer
    private lateinit var foreign: StubHttpServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private var web: WebView? = null
    private var bridge: BlobDownloadBridge? = null
    private val finishedPages = AtomicInteger()

    @Before fun setUp() {
        TestSupport.resetVault()
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
        trusted = StubHttpServer().apply { start() }
        foreign = StubHttpServer().apply { start() }
    }

    @After fun tearDown() {
        TestSupport.instrumentation.runOnMainSync {
            bridge?.close()
            web?.destroy()
        }
        scenario?.close()
        if (::trusted.isInitialized) trusted.stop()
        if (::foreign.isInitialized) foreign.stop()
        TestSupport.resetVault()
    }

    private fun load(
        onReady: (PendingBlobDownload) -> Unit,
        supported: Boolean = true,
        documentStart: Boolean = true,
        onError: (String) -> Unit = {},
        decoder: ((String) -> BlobDownloadMessage?)? = null,
    ) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { activity ->
            val view = WebView(activity)
            web = view
            view.settings.javaScriptEnabled = true
            activity.addContentView(view, FrameLayout.LayoutParams(-1, -1))
            bridge = if (decoder == null) {
                BlobDownload.attach(view, trusted.origin, onReady, onError,
                    supportsMessages = supported, supportsDocumentStart = documentStart)
            } else {
                BlobDownloadBridge(view, trusted.origin, onReady, onError, decoder).also { it.install() }
            }
            view.webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { finishedPages.incrementAndGet() }
            }
            view.loadUrl("${trusted.origin}/")
        }
    }

    private fun evaluate(script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        TestSupport.instrumentation.runOnMainSync {
            web!!.evaluateJavascript(script) { result = it; done.countDown() }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        return result
    }

    @Test fun sameOriginIframeCanDownloadThroughTheSafeBridge() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val done = CountDownLatch(1)
        var received: PendingBlobDownload? = null
        trusted.handler = { request ->
            if (request.path == "/frame") StubResponse(200, """
                <html><body><script>
                addEventListener('load', function () {
                  var a = document.createElement('a');
                  a.href = URL.createObjectURL(new Blob(['same-frame'], {type: 'text/plain'}));
                  a.download = 'frame.txt'; a.click();
                });
                </script></body></html>
            """.trimIndent())
            else StubResponse(200, "<html><body><iframe src='/frame'></iframe></body></html>")
        }
        load({ received = it; done.countDown() })
        assertTrue("同源 iframe 下载未到达原生层", done.await(10, TimeUnit.SECONDS))
        assertEquals("same-frame", String(requireNotNull(received).bytes))
    }

    @Test fun foreignIframeCannotCallBridgeEvenWhenItKnowsTheProtocol() {
        val received = AtomicInteger()
        foreign.handler = { StubResponse(200, """
            <html><body><script>
            if (window.DSHBridge) DSHBridge.postMessage(JSON.stringify({method:'saveBase64',base64:'ZXZpbA==',name:'evil.txt',mime:'text/plain'}));
            </script></body></html>
        """.trimIndent()) }
        trusted.handler = { StubResponse(200, "<html><body><iframe id='child' src='${foreign.origin}/frame' onload=\"this.dataset.loaded='yes'\"></iframe></body></html>") }
        load({ received.incrementAndGet() })
        TestSupport.waitForCondition { evaluate("document.getElementById('child')?.dataset.loaded") == "\"yes\"" }
        assertEquals(0, received.get())
        assertEquals("\"object\"", evaluate("typeof window.DSHBridge"))
    }

    @Test fun unsupportedWebViewHasNoUnsafeDownloadBridge() {
        trusted.handler = { StubResponse(200, "<html><body>ready</body></html>") }
        load({}, supported = false)
        TestSupport.waitForCondition { evaluate("document.body?.textContent") == "\"ready\"" }
        assertNull(bridge)
        assertEquals("\"undefined\"", evaluate("typeof window.DSHBridge"))
    }

    @Test fun messageSupportWithoutDocumentStartDoesNotAdvertiseWorkingDownloads() {
        trusted.handler = { StubResponse(200, "<html><body>ready</body></html>") }
        load({}, supported = true, documentStart = false)
        TestSupport.waitForCondition { evaluate("document.body?.textContent") == "\"ready\"" }
        assertNull(bridge)
        assertEquals("\"undefined\"", evaluate("typeof window.DSHBridge"))
    }

    @Test fun documentStartHookDownloadsBeforeThePageFinishesLoading() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val slowStarted = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val downloaded = CountDownLatch(1)
        trusted.handler = { request ->
            if (request.path == "/slow") {
                slowStarted.countDown()
                releaseSlow.await(10, TimeUnit.SECONDS)
                StubResponse(200, "", contentType = "image/png")
            } else StubResponse(200, """
                <html><body><img src='/slow'><script>
                  var a = document.createElement('a');
                  a.href = URL.createObjectURL(new Blob(['early'], {type: 'text/plain'}));
                  a.download = 'early.txt'; a.click();
                </script></body></html>
            """.trimIndent())
        }
        try {
            load({ downloaded.countDown() })
            assertTrue(slowStarted.await(5, TimeUnit.SECONDS))
            assertTrue("页面加载完成前下载应已可用", downloaded.await(5, TimeUnit.SECONDS))
            assertEquals(0, finishedPages.get())
        } finally { releaseSlow.countDown() }
    }

    @Test fun concurrentMessagesReportBusyInsteadOfSilentlyDroppingTheSecondDownload() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val decoding = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)
        val busy = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val count = AtomicInteger()
        trusted.handler = { StubResponse(200, "<html><body>ready</body></html>") }
        try {
            load({ count.incrementAndGet(); ready.countDown() },
                onError = { if (it == BlobDownload.BUSY_MESSAGE) busy.countDown() },
                decoder = { raw -> decoding.countDown(); releaseDecode.await(10, TimeUnit.SECONDS); BlobDownload.decodeMessage(raw) })
            TestSupport.waitForCondition { evaluate("document.body?.textContent") == "\"ready\"" }
            val send = "DSHBridge.postMessage(JSON.stringify({method:'saveBase64',base64:'eA==',name:'file.txt',mime:'text/plain'}))"
            evaluate(send)
            assertTrue(decoding.await(5, TimeUnit.SECONDS))
            evaluate(send)
            assertTrue("第二次下载需要收到明确的繁忙提示", busy.await(5, TimeUnit.SECONDS))
            releaseDecode.countDown()
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            assertEquals(1, count.get())
        } finally { releaseDecode.countDown() }
    }
}
