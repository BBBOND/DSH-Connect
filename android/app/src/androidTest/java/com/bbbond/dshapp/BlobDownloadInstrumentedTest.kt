package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.openProfile
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.ui.WebViewHostTestHooks
import com.bbbond.dshapp.web.PendingBlobDownload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * DSH Web 的下载是 `URL.createObjectURL(blob)` + `anchor.click()`，WebView 的
 * DownloadListener 不会为 `blob:` 触发。这里用本地桩页面真实跑一次：
 * 页面点击 → 注入脚本读取 blob → JS 桥回传 → 原生收到字节。
 */
@RunWith(AndroidJUnit4::class)
class BlobDownloadInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    private val page = """
        <html><body>
        <h1>BLOB-OK</h1>
        <script>
        function startDownload() {
          var blob = new Blob(['hello-blob'], {type: 'text/plain'});
          var url = URL.createObjectURL(blob);
          var a = document.createElement('a');
          a.href = url;
          a.download = '报告.txt';
          document.body.append(a);
          a.click();
          a.remove();
        }
        </script>
        </body></html>
    """.trimIndent()

    @Before fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, page) }
            start()
        }
    }

    @After fun tearDown() {
        WebViewHostTestHooks.watchBlobDownloads(null)
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        TestSupport.resetVault()
    }

    @Test
    fun blobDownloadReachesNativeSide() {
        val latch = CountDownLatch(1)
        var received: PendingBlobDownload? = null
        WebViewHostTestHooks.watchBlobDownloads {
            received = it
            latch.countDown()
        }
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/ui/"),
            defaultId = "a",
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("web_content")

        // 在页面里真正执行一次 blob 下载。
        val triggered = TestSupport.withWebView { view ->
            view.evaluateJavascript("startDownload()", null)
        }
        assertNotNull("应能在页面里执行下载脚本", triggered)
        assertTrue("网页生成的文件没有到达原生层", latch.await(10, TimeUnit.SECONDS))

        val pending = requireNotNull(received)
        assertEquals("报告.txt", pending.fileName)
        assertEquals("text/plain", pending.mimeType)
        assertEquals("hello-blob", String(pending.bytes, Charsets.UTF_8))
    }

}
