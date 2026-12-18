package com.bbbond.dshapp

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import com.bbbond.dshapp.ui.SharedPreferencesWorkspaceStore
import com.bbbond.dshapp.ui.WebViewHostTestHooks
import com.bbbond.dshapp.ui.WebViewSessions
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/// 仪器测试公共设施：只操作 debug 包（applicationIdSuffix=.debug），重置 DataStore/WebView 状态，
/// 播种非敏感 Profile 并把一次性启动令牌放进内存 TransientEntries。
object TestSupport {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val target: Context get() = instrumentation.targetContext
    val assets: Context get() = instrumentation.context
    private var sessionPrefix = UUID.randomUUID().toString()

    /**
     * 收起输入法。
     *
     * 键盘弹出时底部操作栏可能被遮挡，Compose 的 performClick 注入的触摸会落到键盘上，
     * 表现为「点了保存但没反应」。每个用例开始前与输入文本之后都收一次。
     */
    fun closeIme() {
        runCatching { androidx.test.espresso.Espresso.closeSoftKeyboard() }
    }

    /** Existing UI fixtures assert Chinese copy; make their language independent of the device. */
    fun setTestLanguage(tags: String) {
        check(target.packageName == "com.bbbond.dshapp.debug")
        instrumentation.runOnMainSync {
            if (Build.VERSION.SDK_INT >= 33) {
                target.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tags)
            } else {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
            }
        }
    }

    fun resetVault() {
        check(target.packageName == "com.bbbond.dshapp.debug") { "仅允许在 debug 测试包运行" }
        setTestLanguage("zh-Hans")
        // 真机长时间跑套件会息屏；息屏时 ActivityScenario 不会产生 Compose 层级。
        runCatching { device().wakeUp() }
        closeIme()
        runCatching { device().executeShellCommand("wm dismiss-keyguard") }
        ProfileRepository.clearAllForTesting(target)
        TransientEntries.clear()
        WebViewSessions.resetForTesting()
        // 分屏阵列/开关属于测试包私有偏好：每个用例都从“未使用过分屏”的默认态开始。
        SharedPreferencesWorkspaceStore.clear(target)
        sessionPrefix = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            // 测试包独占：逐 Profile 清理，避免上一个用例的登录态泄漏到下一个。
            runCatching { WebViewSessions.clearAllWebData(target) }
            CookieManager.getInstance().removeAllCookies { done.countDown() }
            WebStorage.getInstance().deleteAllData()
        }
        check(done.await(10, TimeUnit.SECONDS)) { "清除 WebView Cookie 超时" }
    }

    fun profile(
        id: String,
        name: String,
        baseUrl: String,
        token: String? = null,
        status: ProfileStatus = ProfileStatus.ok,
        favorite: Boolean = false,
    ): ConnectionProfile = ConnectionProfile(
        id = id,
        name = name,
        baseUrl = baseUrl,
        status = status,
        favorite = favorite,
        webProfileId = "$sessionPrefix-$id",
        allowPrivateHttp = baseUrl.startsWith("http://"),
        token = token,
        createdAt = "2026-11-17T00:00:00Z",
        updatedAt = "2026-11-17T00:00:00Z",
    )

    fun seed(
        vararg profiles: ConnectionProfile,
        defaultId: String? = null,
        /** 显式播种“上次已加密保存”的令牌；profile.token 仍表示本次启动的一次性入口。 */
        tokens: Map<String, String> = emptyMap(),
    ) {
        val seededTokens = profiles.mapNotNull { p -> p.token?.let { p.id to it } }.toMap() + tokens
        ProfileRepository.seedForTesting(
            target,
            ConnectionVault(profiles = profiles.toList(), defaultProfileId = defaultId),
            // token 同时加密播种，模拟“上次保存过”；重启仓库后 savedEntryUrl 仍可解密。
            tokens = seededTokens,
        )
        // seed 会清空 TransientEntries；启动令牌必须在播种后放入内存，模拟“本次启动”。
        profiles.forEach { profile ->
            profile.token?.let { token ->
                TransientEntries.put(profile.id, TokenUrl.assemble(profile.baseUrl, "token", token))
            }
        }
    }

    fun repo(): ProfileRepository = ProfileRepository.get(target)
    fun device(): UiDevice = UiDevice.getInstance(instrumentation)

    fun ComposeTestRule.waitForText(text: String, substring: Boolean = false, timeout: Long = 15_000) {
        waitUntil(timeout) { onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    fun ComposeTestRule.waitForTag(tag: String, timeout: Long = 15_000) {
        waitUntil(timeout) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    /// 列表即选择器：单击卡片进入工作台；管理操作走显式菜单按钮。
    fun ComposeTestRule.openProfile(id: String) {
        waitForTag("profile_item_$id")
        // 列表是 LazyVerticalGrid：第二张卡可能在视口外，先滚动再点击，避免坐标落在屏幕外。
        onNodeWithTag("profile_item_$id").performScrollTo().performClick()
    }

    /** 等待输入框内容真正落到 Compose 状态，避免输入法与保存点击竞争。 */
    fun ComposeTestRule.waitForFieldText(tag: String, expected: String, timeout: Long = 10_000) {
        waitUntil(timeout) { textOf(tag) == expected }
    }

    /**
     * 填入文本并等待状态落定，避免输入法与点击保存竞争。
     *
     * 地址框会把「完整启动 URL」拆成 baseUrl + token，落定后的显示值不等于原始输入，
     * 因此按 TokenUrl 解析结果比较，而不是字符串全等。
     */
    fun ComposeTestRule.fillField(tag: String, text: String) {
        onNodeWithTag(tag).performTextReplacement(text)
        // 地址框会把完整启动 URL 拆成 baseUrl + token，落定后的值不等于原始输入，
        // 这里只确认「输入已经进入控件」，精确断言交给各自的用例。
        waitUntil(10_000) { textOf(tag).isNotBlank() }
        closeIme()
    }

    fun ComposeTestRule.textOf(tag: String): String =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    fun ComposeTestRule.openMenu(id: String) {
        waitForTag("profile_menu_$id")
        onNodeWithTag("profile_menu_$id").performScrollTo().performClick()
    }

    fun waitForCondition(timeout: Long = 15_000, debug: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(75)
        }
        throw AssertionError("condition timed out after ${timeout}ms ${debug()}")
    }

    private fun findWebView(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findWebView(view.getChildAt(it)) }
        else -> null
    }

    fun <T> withWebView(action: (WebView) -> T): T? {
        var result: T? = null
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
            activity?.window?.decorView?.let(::findWebView)?.let { result = action(it) }
        }
        return result
    }

    /** 当前 Activity 窗口里的全部 WebView（分屏时每个窗口一个）。 */
    fun allWebViews(): List<WebView> {
        val found = mutableListOf<WebView>()
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
            fun walk(view: View) {
                if (view is WebView) found += view
                if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
            activity?.window?.decorView?.let(::walk)
        }
        return found
    }

    /** 分屏/工作区里的 WebView 带 `workspace_web_<profileId>` tag，用于按连接定位实例。 */
    fun webViewFor(profileId: String): WebView? =
        allWebViews().firstOrNull { it.tag == "workspace_web_$profileId" }

    fun jsOn(profileId: String, script: String): String? {
        val done = CountDownLatch(1)
        var value: String? = null
        var started = false
        // allWebViews 自带 runOnMainSync；不能在主线程块里重入，先在当前线程取 WebView 引用。
        val web = webViewFor(profileId)
        instrumentation.runOnMainSync {
            if (web == null) return@runOnMainSync
            started = true
            web.evaluateJavascript(script) { result -> value = result; done.countDown() }
        }
        return if (started && done.await(4, TimeUnit.SECONDS)) value else null
    }

    /** 在指定连接的 WebView 上轮询 JS 结果（页面加载是异步的）。 */
    fun waitForJs(profileId: String, script: String, expected: String, timeout: Long = 20_000) {
        waitForCondition(timeout) { jsOn(profileId, script) == expected }
    }

    fun workspaceManager(): com.bbbond.dshapp.ui.WorkspaceManager? =
        com.bbbond.dshapp.ui.WorkspaceTestHooks.current()

    fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    fun webViewUrl(): String? = withWebView { it.url }
    fun webViewCanGoBack(): Boolean? = withWebView { it.canGoBack() }

    fun webViewHistory(): List<String>? = withWebView { view ->
        val list = view.copyBackForwardList()
        (0 until list.size).mapNotNull { list.getItemAtIndex(it)?.url }
    }

    fun documentsUiVisible(timeout: Long): Boolean = device().wait(
        androidx.test.uiautomator.Until.hasObject(
            androidx.test.uiautomator.By.pkg(Regex("com\\.(google\\.)?android\\.documentsui").toPattern()),
        ),
        timeout,
    )

    fun js(script: String): String? {
        val done = CountDownLatch(1)
        var value: String? = null
        val started = withWebView { web ->
            web.evaluateJavascript(script) { result -> value = result; done.countDown() }
            true
        }
        return if (started == true && done.await(4, TimeUnit.SECONDS)) value else null
    }

    fun cookieFor(url: String): String? {
        val fromWebView = withWebView { WebViewSessions.cookieManager(it).getCookie(url) }
        return fromWebView ?: CookieManager.getInstance().getCookie(url)
    }

    fun sendBackKey() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

    /** 返回键从工作台退出需要二次确认；确认后等待连接列表出现。 */
    fun ComposeTestRule.confirmExitToConnections() {
        waitForTag("web_exit_confirm")
        onNodeWithTag("web_exit_confirm").performClick()
        // 标题随系统语言变化；连接列表的 testTag 是稳定判据。
        waitForTag("profile_grid")
    }

    fun triggerRendererGone(): Boolean {
        var triggered = false
        instrumentation.runOnMainSync { triggered = WebViewHostTestHooks.triggerRendererGone() }
        return triggered
    }

    /** debug 包私有文件扫描：不得出现令牌/会话凭据明文。 */
    fun privateFilesContain(needle: String): Boolean {
        val roots = listOf(
            target.filesDir,
            target.noBackupFilesDir,
            target.cacheDir,
            File(target.applicationInfo.dataDir, "shared_prefs"),
            File(target.applicationInfo.dataDir, "databases"),
        )
        return roots.asSequence()
            .filter { it.exists() }
            .flatMap { root -> root.walkTopDown().filter { it.isFile } }
            .any { file -> runCatching { file.readBytes().toString(Charsets.ISO_8859_1).contains(needle) }.getOrDefault(false) }
    }
}
