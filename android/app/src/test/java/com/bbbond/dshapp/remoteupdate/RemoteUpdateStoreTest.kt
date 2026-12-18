package com.bbbond.dshapp.remoteupdate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM 状态机测试：并发上限、去重、单条失败隔离、202/409/200 触发、1–2s 退避轮询、
 * switching/网络错误的预期重连、后台停止/前台恢复、完成与失败、清理与凭据替换。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteUpdateStoreTest {
    private data class Call(val baseUrl: String, val token: String, val at: Long)

    private class FakeCredentials : RemoteUpdateCredentials {
        val tokens = mutableMapOf<String, String>()
        override fun isCurrent(profile: RemoteUpdateProfile): Boolean = tokens.containsKey(profile.id)
        override fun tokenFor(profile: RemoteUpdateProfile): String? = tokens[profile.id]
    }

    private object FakeMessages : RemoteUpdateMessages {
        override fun startFailed(): String = "start failed"
        override fun conflict(): String = "conflict"
        override fun jobFailed(): String = "job failed"
    }

    private class FakeClient : RemoteUpdateClient {
        val fetchCalls = mutableListOf<Call>()
        val startCalls = mutableListOf<Call>()
        var active = 0
        var maxActive = 0
        var nowMs: () -> Long = { 0 }
        var fetchHandler: suspend (String, String) -> RemoteUpdateFetchResult =
            { _, _ -> error("fetch handler not configured") }
        var startHandler: suspend (String, String) -> RemoteUpdateStartResult =
            { _, _ -> error("start handler not configured") }

        private fun enter() {
            active += 1
            if (active > maxActive) maxActive = active
        }

        private fun exit() {
            active -= 1
        }

        override suspend fun fetch(request: RemoteUpdateRequest): RemoteUpdateFetchResult {
            val baseUrl = request.profile.baseUrl
            val token = request.token
            fetchCalls += Call(baseUrl, token, nowMs())
            enter()
            try {
                return fetchHandler(baseUrl, token)
            } finally {
                exit()
            }
        }

        override suspend fun start(request: RemoteUpdateRequest): RemoteUpdateStartResult {
            val baseUrl = request.profile.baseUrl
            val token = request.token
            startCalls += Call(baseUrl, token, nowMs())
            enter()
            try {
                return startHandler(baseUrl, token)
            } finally {
                exit()
            }
        }
    }

    private class Harness(
        val store: RemoteUpdateStore,
        val client: FakeClient,
        val credentials: FakeCredentials,
    ) {
        val owner = Any()
        val owner2 = Any()
        val records: Map<String, RemoteUpdateRecord> get() = store.records.value
    }

    private fun storeTest(
        initialAcknowledgedNoticeKeys: Set<String> = emptySet(),
        onAcknowledgedNoticeKeysChanged: ((Set<String>) -> Unit)? = null,
        block: suspend TestScope.(Harness) -> Unit,
    ) = runTest {
        val client = FakeClient().apply { nowMs = { testScheduler.currentTime } }
        val credentials = FakeCredentials()
        val store = RemoteUpdateStore(
            scope = this,
            client = client,
            credentials = credentials,
            messages = FakeMessages,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = { 1_000_000L + testScheduler.currentTime },
            initialAcknowledgedNoticeKeys = initialAcknowledgedNoticeKeys,
            onAcknowledgedNoticeKeysChanged = onAcknowledgedNoticeKeysChanged,
        )
        try {
            block(Harness(store, client, credentials))
        } finally {
            store.close()
        }
    }

    /** 在同一个虚拟时间测试里模拟多次进程重建（多个 Store 共享同一份持久 key 集合与假凭据）。 */
    private fun TestScope.newStore(
        client: FakeClient,
        credentials: FakeCredentials,
        initialAcknowledgedNoticeKeys: Set<String>,
        onAcknowledgedNoticeKeysChanged: ((Set<String>) -> Unit)?,
    ) = RemoteUpdateStore(
        scope = this,
        client = client,
        credentials = credentials,
        messages = FakeMessages,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = { 1_000_000L + testScheduler.currentTime },
        initialAcknowledgedNoticeKeys = initialAcknowledgedNoticeKeys,
        onAcknowledgedNoticeKeysChanged = onAcknowledgedNoticeKeysChanged,
    )

    private fun profile(id: String, baseUrl: String = "https://$id.example.com/") = RemoteUpdateProfile(id, baseUrl)

    private fun job(
        state: String,
        id: String = "job-1",
        target: String = "0.3.0-rc.4",
        error: String? = null,
    ) = RemoteUpdateJob(
        id = id,
        state = state,
        target = target,
        previous = "0.3.0-rc.3",
        updated = null,
        restarted = null,
        error = error,
        startedAt = 1_766_000_001L,
        finishedAt = null,
    )

    private fun snapshot(
        current: String = "0.3.0-rc.3",
        latest: String? = "0.3.0-rc.4",
        updateAvailable: Boolean = latest != null && latest != current,
        job: RemoteUpdateJob? = null,
    ) = RemoteUpdateStatus(
        protocol = 1,
        current = current,
        channel = "rc",
        latest = latest,
        updateAvailable = updateAvailable,
        checkedAt = 1_766_000_000L,
        job = job,
    )

    private fun available(current: String = "0.3.0-rc.3", latest: String = "0.3.0-rc.4") =
        RemoteUpdateFetchResult.Supported(snapshot(current = current, latest = latest, updateAvailable = true))

    private fun upToDate(current: String = "0.3.0-rc.4", latest: String = current) =
        RemoteUpdateFetchResult.Supported(snapshot(current = current, latest = latest, updateAvailable = false))

    private fun supported(status: RemoteUpdateStatus) = RemoteUpdateFetchResult.Supported(status)

    // ------------------------------------------------------------ GET / 生命周期 / 并发

    @Test
    fun resumeRefreshesOnlyTokenBackedConnectionsAndDeduplicates() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a"), profile("b")))
        h.client.fetchHandler = { _, _ -> available() }

        runCurrent()
        advanceUntilIdle()
        assertTrue("未进入前台不应请求", h.client.fetchCalls.isEmpty())
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("a"))

        h.store.resume(h.owner)
        advanceUntilIdle()
        assertEquals(1, h.client.fetchCalls.size)
        assertEquals("token-a", h.client.fetchCalls.single().token)
        assertEquals("https://a.example.com/", h.client.fetchCalls.single().baseUrl)
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("b"))
        assertNull("没有保存令牌的连接不请求、不建记录", h.records["b"])
        assertEquals(1_000_000L, h.records["a"]!!.lastCheckedAt)

        // 同一 owner 的重复 ON_RESUME 不得重复请求。
        h.store.resume(h.owner)
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, h.client.fetchCalls.size)

        // 显式刷新会请求，但单连接在途去重由下一个测试覆盖。
        h.store.refreshAll()
        advanceUntilIdle()
        assertEquals(2, h.client.fetchCalls.size)
    }

    @Test
    fun concurrencyIsCappedAtFourAndInFlightRefreshesAreDeduplicated() = storeTest { h ->
        val profiles = (0 until 10).map { profile("p$it") }
        profiles.forEach { h.credentials.tokens[it.id] = "token-${it.id}" }
        h.store.syncProfiles(profiles)
        val gate = CompletableDeferred<Unit>()
        h.client.fetchHandler = { _, _ ->
            gate.await()
            available()
        }

        h.store.resume(h.owner)
        runCurrent()
        assertEquals("同时最多 4 个请求", 4, h.client.fetchCalls.size)
        assertEquals(4, h.client.maxActive)

        // 在途刷新期间再次 resume/refreshAll 不应产生第二波请求。
        h.store.resume(h.owner2)
        h.store.refreshAll()
        h.store.refresh("p0")
        runCurrent()
        assertEquals(4, h.client.fetchCalls.size)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(10, h.client.fetchCalls.size)
        assertEquals(4, h.client.maxActive)
        assertTrue(h.client.maxActive <= 4)
        profiles.forEach { assertTrue(h.store.stateOf(it.id) is RemoteUpdateState.Available) }
    }

    @Test
    fun singleConnectionFailureAndUnsupportedDoNotAffectOthers() = storeTest { h ->
        listOf("a", "b", "c", "d", "e").forEach { h.credentials.tokens[it] = "token-$it" }
        h.store.syncProfiles(listOf("a", "b", "c", "d", "e").map { profile(it) })
        h.client.fetchHandler = { url, _ ->
            when {
                url.contains("//a.") -> available()
                url.contains("//b.") -> RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT)
                url.contains("//c.") -> RemoteUpdateFetchResult.Unsupported
                url.contains("//d.") -> RemoteUpdateFetchResult.Invalid
                else -> RemoteUpdateFetchResult.Unauthorized
            }
        }
        h.store.resume(h.owner)
        advanceUntilIdle()

        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("b"))
        assertEquals(RemoteUpdateState.Unsupported, h.store.stateOf("c"))
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("d"))
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("e"))
        assertEquals(5, h.client.fetchCalls.size)
        assertEquals(1_000_000L, h.records["b"]!!.lastCheckedAt)
        assertNull(h.records["b"]!!.state.checkedAt)
    }

    @Test
    fun stateMappingCoversUpToDateFailedJobAndBadgeRules() = storeTest { h ->
        listOf("u", "f", "nf").forEach { h.credentials.tokens[it] = "token-$it" }
        h.store.syncProfiles(listOf(profile("u"), profile("f"), profile("nf")))
        h.client.fetchHandler = { url, _ ->
            when {
                url.contains("//u.") -> upToDate()
                url.contains("//f.") -> supported(
                    snapshot(job = job("failed", error = "rollback failed"), updateAvailable = true),
                )
                else -> upToDate()
            }
        }
        h.store.resume(h.owner)
        advanceUntilIdle()

        val up = h.store.stateOf("u")
        assertTrue(up is RemoteUpdateState.UpToDate)
        assertEquals("0.3.0-rc.4", up.currentVersion)
        assertFalse(up.showsUpdateBadge)

        val failed = h.store.stateOf("f") as RemoteUpdateState.Failed
        assertEquals("rollback failed", failed.message)
        assertTrue(failed.updateAvailable)
        assertTrue("失败但仍有更新时保留蓝点", failed.showsUpdateBadge)
        assertEquals("0.3.0-rc.3", failed.currentVersion)
        assertEquals("0.3.0-rc.4", failed.latestVersion)

        val failedNoBadge = RemoteUpdateState.Failed(
            message = "x", updateAvailable = false, latestVersion = "0.3.0-rc.4",
        )
        assertFalse(failedNoBadge.showsUpdateBadge)
        assertFalse(RemoteUpdateState.Unknown.showsUpdateBadge)
        assertFalse(RemoteUpdateState.Unsupported.showsUpdateBadge)
        assertFalse(RemoteUpdateState.UpToDate().showsUpdateBadge)
        assertFalse(RemoteUpdateState.Updating(job("staging"), updateAvailable = true).showsUpdateBadge)
    }

    // ------------------------------------------------------------ 触发/轮询/后台恢复

    private fun TestScope.recordEvents(h: Harness): MutableList<RemoteUpdateEvent> {
        val events = mutableListOf<RemoteUpdateEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            h.store.events.collect { events += it }
        }
        return events
    }

    @Test
    fun trigger202PollsWithBackoffKeepsUpdatingOnSwitchingNetworkErrorsThenCompletesOnce() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        val queue = ArrayDeque<RemoteUpdateFetchResult>()
        queue += available()
        queue += supported(snapshot(job = job("staging")))
        queue += supported(snapshot(job = job("switching")))
        queue += RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT)
        queue += RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.NETWORK)
        queue += supported(
            snapshot(
                current = "0.3.0-rc.4",
                latest = "0.3.0-rc.4",
                updateAvailable = false,
                job = job("completed"),
            ),
        )
        h.client.fetchHandler = { _, _ -> queue.removeFirst() }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        val events = recordEvents(h)

        h.store.resume(h.owner)
        advanceUntilIdle()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)

        h.store.triggerUpdate("a")
        runCurrent()
        assertEquals(1, h.client.startCalls.size)
        assertEquals("token-a", h.client.startCalls.single().token)
        val queued = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("queued", queued.job.state)
        assertEquals(1, h.client.fetchCalls.size)
        assertEquals(
            "202 接受后立刻发出 Started 辅助事件（横幅由 Updating 状态驱动）",
            listOf(RemoteUpdateEvent.Started("a", "0.3.0-rc.4")),
            events,
        )
        assertNull("进行中不保留旧结果通知", h.store.notices.value["a"])
        // 202 后立即进入 updating，开始轮询前不能再次 POST。
        h.store.triggerUpdate("a")
        runCurrent()
        assertEquals(1, h.client.startCalls.size)

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)
        assertEquals(1_000L, h.client.fetchCalls[1].at)
        assertEquals("staging", (h.store.stateOf("a") as RemoteUpdateState.Updating).job.state)

        // 退避：第二次等待 1.5s（1s → 1.5s → 2s 封顶）。
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, h.client.fetchCalls.size)
        assertEquals(2_500L, h.client.fetchCalls[2].at)
        assertEquals("switching", (h.store.stateOf("a") as RemoteUpdateState.Updating).job.state)

        // switching 期间 GET 超时/断网都是预期重连，不进入 Failed，并标记 reconnecting。
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(4, h.client.fetchCalls.size)
        val timedOut = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertTrue("超时后仍在更新中且标记重连", timedOut.reconnecting)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(5, h.client.fetchCalls.size)
        val stillSwitching = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("switching", stillSwitching.job.state)
        assertTrue(stillSwitching.reconnecting)
        assertFalse(stillSwitching.showsUpdateBadge)
        assertEquals(1, events.size)
        assertTrue(events.single() is RemoteUpdateEvent.Started)
        assertNull(h.store.notices.value["a"])

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(6, h.client.fetchCalls.size)
        val done = h.store.stateOf("a")
        assertTrue(done is RemoteUpdateState.UpToDate)
        assertEquals("0.3.0-rc.4", done.currentVersion)
        assertFalse(done.showsUpdateBadge)
        assertEquals(
            listOf(
                RemoteUpdateEvent.Started("a", "0.3.0-rc.4"),
                RemoteUpdateEvent.Completed("a", "0.3.0-rc.4"),
            ),
            events,
        )
        val notice = h.store.notices.value["a"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.4", notice.version)
        assertEquals("0.3.0-rc.4", notice.targetVersion)
        assertEquals("job-1", notice.jobId)

        // 终态后停止轮询，完成事件只发一次，持久通知保留。
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(6, h.client.fetchCalls.size)
        assertEquals(2, events.size)
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)
    }

    @Test
    fun backgroundStopsPollingAndForegroundRechecksImmediately() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        var current: RemoteUpdateFetchResult = available()
        h.client.fetchHandler = { _, _ -> current }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        val events = recordEvents(h)

        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()

        current = supported(snapshot(job = job("staging")))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)
        assertEquals("staging", (h.store.stateOf("a") as RemoteUpdateState.Updating).job.state)

        h.store.pause(h.owner)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("进入后台后停止轮询", 2, h.client.fetchCalls.size)
        assertTrue("后台保留进行中状态", h.store.stateOf("a") is RemoteUpdateState.Updating)
        assertEquals(listOf(RemoteUpdateEvent.Started("a", "0.3.0-rc.4")), events)

        current = supported(
            snapshot(
                current = "0.3.0-rc.4",
                latest = "0.3.0-rc.4",
                updateAvailable = false,
                job = job("completed"),
            ),
        )
        h.store.resume(h.owner)
        runCurrent()
        assertEquals("回到前台立即重查", 3, h.client.fetchCalls.size)
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.UpToDate)
        assertEquals(
            listOf(
                RemoteUpdateEvent.Started("a", "0.3.0-rc.4"),
                RemoteUpdateEvent.Completed("a", "0.3.0-rc.4"),
            ),
            events,
        )
        assertTrue(
            "后台期间完成后回前台仍得到持久完成通知",
            h.store.notices.value["a"] is RemoteUpdateNotice.Completed,
        )

        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, h.client.fetchCalls.size)
        // 再次刷新同一 completed 任务不重复弹完成事件，也不清掉未关闭通知。
        h.store.refreshAll()
        advanceUntilIdle()
        assertEquals(4, h.client.fetchCalls.size)
        assertEquals(2, events.size)
        assertEquals("0.3.0-rc.4", (h.store.notices.value["a"] as RemoteUpdateNotice.Completed).version)
    }

    @Test
    fun multipleForegroundOwnersKeepPollingUntilAllPause() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }

        h.store.resume(h.owner)
        h.store.resume(h.owner2)
        advanceUntilIdle()
        assertEquals("两个首页实例共享同一存储且请求去重", 1, h.client.fetchCalls.size)

        h.client.fetchHandler = { _, _ -> supported(snapshot(job = job("staging"))) }
        h.store.triggerUpdate("a")
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)

        h.store.pause(h.owner)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals("还有一个首页实例在前台，继续轮询", 3, h.client.fetchCalls.size)

        h.store.pause(h.owner2)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, h.client.fetchCalls.size)
    }

    @Test
    fun trigger409AdoptsExistingJobAndStartedUpdateContinuesPolling() = storeTest { h ->
        listOf("a", "b").forEach { h.credentials.tokens[it] = "token-$it" }
        h.store.syncProfiles(listOf(profile("a"), profile("b")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()

        h.client.startHandler = { url, _ ->
            if (url.contains("//a.")) {
                RemoteUpdateStartResult.Conflict(job("switching", id = "other-job"), error = null)
            } else {
                RemoteUpdateStartResult.Conflict(null, "lock held by desktop update")
            }
        }
        val events = recordEvents(h)
        h.store.triggerUpdate("a")
        h.store.triggerUpdate("b")
        runCurrent()

        val adopted = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("other-job", adopted.job.id)
        assertEquals("switching", adopted.job.state)
        assertEquals(
            "409 采用已有任务同样立即发出 Started 反馈",
            listOf(RemoteUpdateEvent.Started("a", "0.3.0-rc.4")),
            events,
        )
        val locked = h.store.stateOf("b") as RemoteUpdateState.Failed
        assertEquals("lock held by desktop update", locked.message)
        assertTrue(locked.updateAvailable)
        assertTrue(locked.showsUpdateBadge)
        val lockedNotice = h.store.notices.value["b"] as RemoteUpdateNotice.Failed
        assertEquals("lock held by desktop update", lockedNotice.message)
        assertNull(lockedNotice.jobId)

        h.client.fetchHandler = { url, _ ->
            if (url.contains("//a.")) {
                supported(
                    snapshot(
                        current = "0.3.0-rc.4", latest = "0.3.0-rc.4", updateAvailable = false,
                        job = job("completed", id = "other-job"),
                    ),
                )
            } else {
                available()
            }
        }
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue("409 采用的任务会被继续轮询到完成", h.store.stateOf("a") is RemoteUpdateState.UpToDate)
    }

    @Test
    fun staleGetThatStartedBeforeAcceptedPostCannotOverwriteAdoptedJob() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()

        val oldGetGate = CompletableDeferred<Unit>()
        var serveOldGet = true
        h.client.fetchHandler = { _, _ ->
            if (serveOldGet) {
                // 模拟已进入阻塞网络 I/O 的旧 GET：即使协程取消，响应也会迟到并被忽略。
                withContext(NonCancellable) { oldGetGate.await() }
                available()
            } else {
                supported(snapshot(current = "0.3.0-rc.4", latest = "0.3.0-rc.4", updateAvailable = false, job = job("completed")))
            }
        }
        h.store.refresh("a")
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)

        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.store.triggerUpdate("a")
        runCurrent()
        val adopted = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("queued", adopted.job.state)

        serveOldGet = false
        oldGetGate.complete(Unit)
        runCurrent()
        assertTrue(
            "旧 GET 的 available 不得覆盖已采纳的 updating",
            h.store.stateOf("a") is RemoteUpdateState.Updating,
        )

        advanceTimeBy(1_000)
        runCurrent()
        assertTrue("新轮询仍须运行并读到终态", h.store.stateOf("a") is RemoteUpdateState.UpToDate)
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)
    }

    @Test
    fun unauthorizedDuringPollingStopsPollingAndLeavesUpdating() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        val queue = ArrayDeque<RemoteUpdateFetchResult>()
        queue += available()
        queue += RemoteUpdateFetchResult.Unauthorized
        h.client.fetchHandler = { _, _ -> queue.removeFirst() }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Updating)

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("a"))
        val callsAfter401 = h.client.fetchCalls.size
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("401 后不得继续轮询", callsAfter401, h.client.fetchCalls.size)
    }

    @Test
    fun trigger200UpToDateRefreshesToUpToDateWithoutPolling() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.UpToDate("0.3.0-rc.4", "0.3.0-rc.4") }
        h.store.triggerUpdate("a")
        runCurrent()

        val state = h.store.stateOf("a")
        assertTrue(state is RemoteUpdateState.UpToDate)
        assertEquals("0.3.0-rc.4", state.currentVersion)
        assertFalse(state.showsUpdateBadge)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("up_to_date 不启动轮询", 1, h.client.fetchCalls.size)
    }

    @Test
    fun triggerNetworkFailureReconcilesByGetAndDoesNotReportStartFailure() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        val queue = ArrayDeque<RemoteUpdateFetchResult>()
        queue += available()
        queue += available()
        h.client.fetchHandler = { _, _ -> queue.removeFirst() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT) }
        h.store.triggerUpdate("a")
        runCurrent()

        val reconciled = h.store.stateOf("a") as RemoteUpdateState.Available
        assertEquals("0.3.0-rc.3", reconciled.currentVersion)
        assertEquals("0.3.0-rc.4", reconciled.latestVersion)
        assertEquals("不确定的 POST 后立即 GET 对账", 2, h.client.fetchCalls.size)
        assertNull("未确认失败时不生成失败通知", h.store.notices.value["a"])

        // 服务端明确没有新任务时仍是可用更新，可以再次 POST。
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.store.triggerUpdate("a")
        runCurrent()
        assertEquals(2, h.client.startCalls.size)
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Updating)
    }

    @Test
    fun lostAcceptedResponseIsReconciledToRunningJobInsteadOfFailed() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        var reconciliation = 0
        h.client.fetchHandler = { _, _ ->
            when (reconciliation++) {
                0 -> available()
                1 -> supported(snapshot(job = job("staging")))
                else -> supported(
                    snapshot(
                        current = "0.3.0-rc.4",
                        latest = "0.3.0-rc.4",
                        updateAvailable = false,
                        job = job("completed"),
                    ),
                )
            }
        }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT) }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()

        val running = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("staging", running.job.state)
        assertNull("实际已接受时不得生成启动失败通知", h.store.notices.value["a"])

        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.UpToDate)
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)
        assertFalse(h.store.notices.value["a"] is RemoteUpdateNotice.Failed)
    }

    @Test
    fun explicitStartRejectionStillFailsAndNotifies() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.HttpError(400, "bad request") }
        h.store.triggerUpdate("a")
        runCurrent()

        val failed = h.store.stateOf("a") as RemoteUpdateState.Failed
        assertEquals("start failed", failed.message)
        assertEquals(1, h.client.fetchCalls.size)
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Failed)
    }

    @Test
    fun duplicateTriggersWhilePostInFlightSendOnlyOneRequest() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        h.client.startHandler = { _, _ ->
            gate.await()
            RemoteUpdateStartResult.Accepted(job("queued"))
        }
        h.store.triggerUpdate("a")
        h.store.triggerUpdate("a")
        runCurrent()
        assertEquals(1, h.client.startCalls.size)
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)
        h.store.triggerUpdate("a")
        runCurrent()
        assertEquals(1, h.client.startCalls.size)

        gate.complete(Unit)
        runCurrent()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Updating)
    }

    @Test
    fun serverFailedJobShowsErrorRetainsBadgeStopsPollingAndCanRetry() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        val queue = ArrayDeque<RemoteUpdateFetchResult>()
        queue += available()
        queue += supported(
            snapshot(
                current = "0.3.0-rc.3",
                latest = "0.3.0-rc.4",
                updateAvailable = true,
                job = job("failed", error = "rollback failed"),
            ),
        )
        h.client.fetchHandler = { _, _ -> queue.removeFirst() }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        val events = recordEvents(h)
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()

        val failed = h.store.stateOf("a") as RemoteUpdateState.Failed
        assertEquals("rollback failed", failed.message)
        assertTrue(failed.updateAvailable)
        assertTrue("失败但 updateAvailable 仍为 true → 保留蓝点", failed.showsUpdateBadge)
        assertEquals("0.3.0-rc.3", failed.currentVersion)
        assertEquals(
            "服务端 failed 只发出 Started，不应发出 Completed",
            listOf(RemoteUpdateEvent.Started("a", "0.3.0-rc.4")),
            events,
        )
        val notice = h.store.notices.value["a"] as RemoteUpdateNotice.Failed
        assertEquals("rollback failed", notice.message)
        assertEquals("0.3.0-rc.4", notice.targetVersion)
        assertEquals("job-1", notice.jobId)

        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("终态后停止轮询", 2, h.client.fetchCalls.size)
        assertTrue("失败通知在终态后保留", h.store.notices.value["a"] is RemoteUpdateNotice.Failed)

        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued", id = "job-2")) }
        h.store.triggerUpdate("a")
        runCurrent()
        val retried = h.store.stateOf("a") as RemoteUpdateState.Updating
        assertEquals("job-2", retried.job.id)
        assertNull("重试被接受后清掉旧失败通知，改由进行中横幅/新结果通知展示", h.store.notices.value["a"])
    }

    @Test
    fun completedJobDoesNotSuppressALaterAvailableUpdate() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        val queue = ArrayDeque<RemoteUpdateFetchResult>()
        queue += available()
        queue += supported(
            snapshot(
                current = "0.3.0-rc.4",
                        latest = "0.3.0-rc.5",
                        updateAvailable = true,
                        job = job("completed"),
            ),
        )
        h.client.fetchHandler = { _, _ -> queue.removeFirst() }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()

        val next = h.store.stateOf("a") as RemoteUpdateState.Available
        assertEquals("0.3.0-rc.4", next.currentVersion)
        assertEquals("0.3.0-rc.5", next.latestVersion)
        assertTrue("旧 completed job 不得压制后续 available", next.showsUpdateBadge)
        val notice = h.store.notices.value["a"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.4", notice.version)
    }

    // ------------------------------------------------------------ 清理 / 凭据

    @Test
    fun syncProfilesClearsStateOnDeleteAddressChangeAndCredentialClear() = storeTest { h ->
        listOf("a", "b", "c").forEach { h.credentials.tokens[it] = "token-$it" }
        h.store.syncProfiles(listOf(profile("a"), profile("b"), profile("c")))
        h.client.fetchHandler = { url, _ ->
            if (url.contains("//b.") && url.endsWith("/v2/")) available() else available()
        }
        h.store.resume(h.owner)
        advanceUntilIdle()
        assertEquals(3, h.client.fetchCalls.size)

        // 删除 a、改址 b：a 的状态丢弃，b 的旧状态丢弃并按新地址补查。
        h.store.syncProfiles(listOf(profile("b", "https://b.example.com/v2/"), profile("c")))
        advanceUntilIdle()
        assertNull(h.records["a"])
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("a"))
        val bCall = h.client.fetchCalls.last()
        assertEquals("https://b.example.com/v2/", bCall.baseUrl)
        assertTrue(h.store.stateOf("b") is RemoteUpdateState.Available)
        assertEquals(4, h.client.fetchCalls.size)

        // 凭据清除：即使连接仍存在且前台，也立即丢弃状态且不再请求。
        h.credentials.tokens.remove("c")
        h.store.syncProfiles(listOf(profile("b", "https://b.example.com/v2/"), profile("c")))
        advanceUntilIdle()
        assertNull(h.records["c"])
        assertEquals(RemoteUpdateState.Unknown, h.store.stateOf("c"))
        assertEquals("没有令牌不再请求", 4, h.client.fetchCalls.size)

        // 前台状态无关的字段变化（这里重复同步同样列表）不会触发请求。
        h.store.syncProfiles(listOf(profile("b", "https://b.example.com/v2/"), profile("c")))
        advanceUntilIdle()
        assertEquals(4, h.client.fetchCalls.size)
    }

    @Test
    fun removingOrAddressChangingUpdatingProfileStopsPolling() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.client.fetchHandler = { _, _ -> supported(snapshot(job = job("staging"))) }
        h.store.triggerUpdate("a")
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.client.fetchCalls.size)

        h.store.syncProfiles(emptyList())
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("删除连接后停止轮询", 2, h.client.fetchCalls.size)
        assertNull(h.records["a"])
        assertTrue(h.client.startCalls.size == 1)
    }

    @Test
    fun tokenReplacementDiscardsOldStateAndUsesNewBearerToken() = storeTest { h ->
        h.credentials.tokens["a"] = "token-old"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)

        h.credentials.tokens["a"] = "token-new"
        h.client.fetchHandler = { _, _ -> RemoteUpdateFetchResult.Unsupported }
        h.store.syncProfiles(listOf(profile("a").copy(generation = 2)))
        advanceUntilIdle()
        assertEquals(2, h.client.fetchCalls.size)
        assertEquals("token-new", h.client.fetchCalls.last().token)
        assertEquals(RemoteUpdateState.Unsupported, h.store.stateOf("a"))
        assertFalse(h.store.stateOf("a").showsUpdateBadge)
    }

    @Test
    fun triggerOnUnknownOrUpToDateDoesNothing() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> upToDate() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.UpToDate)

        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        h.store.triggerUpdate("a")
        runCurrent()
        assertTrue(h.client.startCalls.isEmpty())
        assertEquals(1, h.client.fetchCalls.size)
    }
    // ------------------------------------------------------------ 持久结果通知（完成/失败横幅）

    @Test
    fun completedNoticeIsPersistentDismissibleAndNotRecreatedForSameJob() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        var current: RemoteUpdateFetchResult = available()
        h.client.fetchHandler = { _, _ -> current }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        val events = recordEvents(h)
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()
        assertNull("进行中只有横幅状态，没有终态通知", h.store.notices.value["a"])

        current = supported(
            snapshot(
                current = "0.3.0-rc.4",
                latest = "0.3.0-rc.4",
                updateAvailable = false,
                job = job("completed", id = "job-c"),
            ),
        )
        advanceTimeBy(1_000)
        runCurrent()
        val notice = h.store.notices.value["a"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.4", notice.version)
        assertEquals("0.3.0-rc.4", notice.targetVersion)
        assertEquals("job-c", notice.jobId)

        // 首页重组/再次前台会重新 GET 同一 completed 任务：通知不清、不重复发 Completed 事件。
        h.store.resume(h.owner2)
        advanceUntilIdle()
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)
        assertEquals(2, events.size)
        assertEquals(1, events.count { it is RemoteUpdateEvent.Completed })

        // 用户手动关闭后，同一任务的后续刷新不再重新创建。
        h.store.dismissNotice("a")
        assertNull(h.store.notices.value["a"])
        h.store.refreshAll()
        advanceUntilIdle()
        assertNull("关闭后同一 job 不复发", h.store.notices.value["a"])
        assertEquals(2, events.size)

        // 有新的更新并完成时，仍会生成新的持久结果通知。
        current = available(current = "0.3.0-rc.4", latest = "0.3.0-rc.5")
        h.store.refreshAll()
        advanceUntilIdle()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Available)
        h.client.startHandler = { _, _ ->
            RemoteUpdateStartResult.Accepted(job("queued", id = "job-d", target = "0.3.0-rc.5"))
        }
        h.store.triggerUpdate("a")
        runCurrent()
        assertNull("新更新被接受后清掉旧通知", h.store.notices.value["a"])
        current = supported(
            snapshot(
                current = "0.3.0-rc.5",
                latest = "0.3.0-rc.5",
                updateAvailable = false,
                job = job("completed", id = "job-d", target = "0.3.0-rc.5"),
            ),
        )
        advanceTimeBy(1_000)
        runCurrent()
        val nextNotice = h.store.notices.value["a"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.5", nextNotice.version)
        assertEquals("job-d", nextNotice.jobId)
    }

    @Test
    fun failedNoticePersistsAfterDismissAndNewCompletedJobCreatesFreshNotice() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        var current: RemoteUpdateFetchResult = available()
        h.client.fetchHandler = { _, _ -> current }
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.Accepted(job("queued")) }
        val events = recordEvents(h)
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.store.triggerUpdate("a")
        runCurrent()

        current = supported(
            snapshot(
                current = "0.3.0-rc.3",
                latest = "0.3.0-rc.4",
                updateAvailable = true,
                job = job("failed", id = "job-f", error = "rollback failed"),
            ),
        )
        advanceTimeBy(1_000)
        runCurrent()
        val notice = h.store.notices.value["a"] as RemoteUpdateNotice.Failed
        assertEquals("rollback failed", notice.message)
        assertEquals("0.3.0-rc.4", notice.targetVersion)
        assertEquals("job-f", notice.jobId)

        h.store.refreshAll()
        advanceUntilIdle()
        assertEquals("failed 不发 Completed 事件（只有 Started）", 0, events.count { it is RemoteUpdateEvent.Completed })
        assertTrue("重复读到同一失败任务不改变通知", h.store.notices.value["a"] is RemoteUpdateNotice.Failed)

        h.store.dismissNotice("a")
        assertNull(h.store.notices.value["a"])
        h.store.refreshAll()
        advanceUntilIdle()
        assertNull("关闭后同一 failed job 不反复弹出", h.store.notices.value["a"])

        // 重试被接受后进入进行中（旧失败通知已被清除），成功后生成新通知。
        h.client.startHandler = { _, _ ->
            RemoteUpdateStartResult.Accepted(job("queued", id = "job-g"))
        }
        h.store.triggerUpdate("a")
        runCurrent()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Updating)
        assertNull(h.store.notices.value["a"])

        current = supported(
            snapshot(
                current = "0.3.0-rc.4",
                latest = "0.3.0-rc.4",
                updateAvailable = false,
                job = job("completed", id = "job-g"),
            ),
        )
        advanceTimeBy(1_000)
        runCurrent()
        val completed = h.store.notices.value["a"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.4", completed.version)
        assertEquals("job-g", completed.jobId)
    }

    @Test
    fun triggerFailureCreatesFailedNoticeAndRetryToUpToDateClearsIt() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ -> available() }
        h.store.resume(h.owner)
        advanceUntilIdle()
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.HttpError(400, "bad request") }
        h.store.triggerUpdate("a")
        runCurrent()

        val first = h.store.notices.value["a"] as RemoteUpdateNotice.Failed
        assertEquals("start failed", first.message)
        assertEquals("0.3.0-rc.4", first.targetVersion)
        assertNull(first.jobId)
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.Failed)

        // 无 job 的本地失败关闭后，用户再次点重试仍失败时应重新提示。
        h.store.dismissNotice("a")
        assertNull(h.store.notices.value["a"])
        h.store.triggerUpdate("a")
        runCurrent()
        assertTrue("新的本地失败应重新产生通知", h.store.notices.value["a"] is RemoteUpdateNotice.Failed)

        // 这次 POST 返回 up_to_date：清掉旧失败通知并刷新为无更新。
        h.client.startHandler = { _, _ -> RemoteUpdateStartResult.UpToDate("0.3.0-rc.4", "0.3.0-rc.4") }
        h.store.triggerUpdate("a")
        runCurrent()
        assertTrue(h.store.stateOf("a") is RemoteUpdateState.UpToDate)
        assertNull(h.store.notices.value["a"])
    }

    @Test
    fun initialTerminalJobFromServerCreatesPersistentNoticeAfterProcessRebuild() = storeTest { h ->
        h.credentials.tokens["c"] = "token-c"
        h.credentials.tokens["f"] = "token-f"
        h.store.syncProfiles(listOf(profile("c"), profile("f")))
        h.client.fetchHandler = { url, _ ->
            if (url.contains("//c.")) {
                supported(
                    snapshot(
                        current = "0.3.0-rc.4",
                        latest = "0.3.0-rc.4",
                        updateAvailable = false,
                        job = job("completed", id = "job-c-old"),
                    ),
                )
            } else {
                supported(
                    snapshot(
                        current = "0.3.0-rc.3",
                        latest = "0.3.0-rc.4",
                        updateAvailable = true,
                        job = job("failed", id = "job-f-old", error = "old failure"),
                    ),
                )
            }
        }
        val events = recordEvents(h)
        h.store.resume(h.owner)
        advanceUntilIdle()

        val completed = h.store.notices.value["c"] as RemoteUpdateNotice.Completed
        assertEquals("0.3.0-rc.4", completed.version)
        assertEquals("job-c-old", completed.jobId)
        val failed = h.store.notices.value["f"] as RemoteUpdateNotice.Failed
        assertEquals("old failure", failed.message)
        assertEquals("job-f-old", failed.jobId)
        assertTrue("冷启动读到终态任务只产生持久通知，不补发一次性事件", events.isEmpty())

        h.store.refreshAll()
        advanceUntilIdle()
        assertTrue(h.store.notices.value["c"] is RemoteUpdateNotice.Completed)
        assertTrue(h.store.notices.value["f"] is RemoteUpdateNotice.Failed)

        h.store.dismissNotice("c")
        h.store.dismissNotice("f")
        h.store.refreshAll()
        advanceUntilIdle()
        assertNull(h.store.notices.value["c"])
        assertNull(h.store.notices.value["f"])
    }

    @Test
    fun deletingChangingAddressOrClearingCredentialDropsPendingNotice() = storeTest { h ->
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a")))
        h.client.fetchHandler = { _, _ ->
            supported(
                snapshot(
                    current = "0.3.0-rc.4",
                    latest = "0.3.0-rc.4",
                    updateAvailable = false,
                    job = job("completed", id = "job-c"),
                ),
            )
        }
        h.store.resume(h.owner)
        advanceUntilIdle()
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)

        // 改址：旧蓝点/旧结果通知都不能沿用到新地址。
        h.store.syncProfiles(listOf(profile("a", "https://a.example.com/v2/")))
        advanceUntilIdle()
        val afterChange = h.store.notices.value["a"]
        assertTrue(
            "改址后的新查询若读到同一终态任务会按新连接重新记录（旧地址通知先被丢弃）",
            afterChange is RemoteUpdateNotice.Completed,
        )

        // 清除凭据：立即丢弃通知且不再请求。
        h.credentials.tokens.remove("a")
        h.store.syncProfiles(listOf(profile("a", "https://a.example.com/v2/")))
        advanceUntilIdle()
        assertNull(h.store.notices.value["a"])

        // 删除连接：通知同样丢弃。
        h.credentials.tokens["a"] = "token-a"
        h.store.syncProfiles(listOf(profile("a", "https://a.example.com/v2/")))
        h.store.refreshAll()
        advanceUntilIdle()
        assertTrue(h.store.notices.value["a"] is RemoteUpdateNotice.Completed)
        h.store.syncProfiles(emptyList())
        advanceUntilIdle()
        assertNull(h.store.notices.value["a"])
    }
    // ------------------------------------------------------------ 已关闭提醒的持久化去重

    @Test
    fun acknowledgedCompletedNoticeSurvivesProcessRestart_andUnclosedOrNewJobStillNotifies() = runTest {
        val client = FakeClient().apply { nowMs = { testScheduler.currentTime } }
        val credentials = FakeCredentials().apply { tokens["a"] = "token-a" }
        val persisted = mutableSetOf<String>()
        val onChanged: (Set<String>) -> Unit = { next ->
            persisted.clear()
            persisted.addAll(next)
        }
        var current: RemoteUpdateFetchResult = supported(
            snapshot(
                current = "0.3.0-rc.4",
                latest = "0.3.0-rc.4",
                updateAvailable = false,
                job = job("completed", id = "job-1"),
            ),
        )
        client.fetchHandler = { _, _ -> current }

        // 第一次进程：看到最近 completed 结果提醒，但用户尚未关闭。
        val first = newStore(client, credentials, persisted.toSet(), onChanged)
        try {
            first.syncProfiles(listOf(profile("a")))
            first.resume("owner-1")
            advanceUntilIdle()
            assertTrue(first.notices.value["a"] is RemoteUpdateNotice.Completed)
            assertTrue("未关闭时不应写入 ack", persisted.isEmpty())
        } finally {
            first.close()
        }

        // 进程重建后首次打开：用户还没关闭 → 仍能看到该结果提醒。
        val second = newStore(client, credentials, persisted.toSet(), onChanged)
        try {
            second.syncProfiles(listOf(profile("a")))
            second.resume("owner-2")
            advanceUntilIdle()
            val shownAgain = second.notices.value["a"]
            assertTrue("未关闭的完成提醒在进程重建后仍应显示", shownAgain is RemoteUpdateNotice.Completed)
            assertEquals("job-1", (shownAgain as RemoteUpdateNotice.Completed).jobId)

            second.dismissNotice("a")
            assertNull(second.notices.value["a"])
            assertTrue("用户关闭后应回调持久化", persisted.isNotEmpty())
            assertTrue("持久 key 只含 profile/job 或版本，不含 token/URL: $persisted",
                persisted.none { it.contains("token-a") || it.contains("http") || it.contains("example.com") || it.contains("/") })
            assertEquals(1, persisted.size)
            assertTrue(persisted.single().contains("job-1"))
        } finally {
            second.close()
        }

        // 再次冷启动：同一 job 已被确认关闭 → 不再出现。
        val third = newStore(client, credentials, persisted.toSet(), onChanged)
        try {
            third.syncProfiles(listOf(profile("a")))
            third.resume("owner-3")
            advanceUntilIdle()
            assertNull("已关闭的同一 job 在重启后不得再次提醒", third.notices.value["a"])
            assertTrue(third.stateOf("a") is RemoteUpdateState.UpToDate)
            val persistedBeforeNoop = persisted.toSet()
            third.dismissNotice("a")
            assertEquals("没有通知时关闭不应改写持久集合", persistedBeforeNoop, persisted)

            // 新 job id 仍然正常提醒（不受旧 job 已确认影响）。
            current = supported(
                snapshot(
                    current = "0.3.0-rc.5",
                    latest = "0.3.0-rc.5",
                    updateAvailable = false,
                    job = job("completed", id = "job-2", target = "0.3.0-rc.5"),
                ),
            )
            third.refreshAll()
            advanceUntilIdle()
            val fresh = third.notices.value["a"] as RemoteUpdateNotice.Completed
            assertEquals("job-2", fresh.jobId)
            assertEquals("0.3.0-rc.5", fresh.version)
            third.dismissNotice("a")
            assertTrue("新 job 关闭后追加到持久集合", persisted.any { it.contains("job-2") })
            assertTrue("旧 job 的确认仍保留", persisted.any { it.contains("job-1") })
        } finally {
            third.close()
        }
    }

    @Test
    fun acknowledgedFailedNoticePersistsAfterRestart_andNewFailedJobStillNotifies() = runTest {
        val client = FakeClient().apply { nowMs = { testScheduler.currentTime } }
        val credentials = FakeCredentials().apply { tokens["a"] = "token-a" }
        val persisted = mutableSetOf<String>()
        val onChanged: (Set<String>) -> Unit = { next ->
            persisted.clear()
            persisted.addAll(next)
        }
        var current: RemoteUpdateFetchResult = supported(
            snapshot(
                current = "0.3.0-rc.3",
                latest = "0.3.0-rc.4",
                updateAvailable = true,
                job = job("failed", id = "job-f1", error = "boom one"),
            ),
        )
        client.fetchHandler = { _, _ -> current }

        val first = newStore(client, credentials, persisted.toSet(), onChanged)
        try {
            first.syncProfiles(listOf(profile("a")))
            first.resume("owner-1")
            advanceUntilIdle()
            assertTrue(first.notices.value["a"] is RemoteUpdateNotice.Failed)
            first.dismissNotice("a")
            assertTrue(persisted.any { it.contains("job-f1") })
        } finally {
            first.close()
        }

        val second = newStore(client, credentials, persisted.toSet(), onChanged)
        try {
            second.syncProfiles(listOf(profile("a")))
            second.resume("owner-2")
            advanceUntilIdle()
            assertNull("已关闭的 failed job 在重启后不再提醒", second.notices.value["a"])
            assertTrue(second.stateOf("a") is RemoteUpdateState.Failed)

            current = supported(
                snapshot(
                    current = "0.3.0-rc.3",
                    latest = "0.3.0-rc.4",
                    updateAvailable = true,
                    job = job("failed", id = "job-f2", error = "boom two"),
                ),
            )
            second.refreshAll()
            advanceUntilIdle()
            val fresh = second.notices.value["a"] as RemoteUpdateNotice.Failed
            assertEquals("job-f2", fresh.jobId)
            assertEquals("boom two", fresh.message)
        } finally {
            second.close()
        }
    }
}
