package com.bbbond.dshapp.remoteupdate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.bbbond.dshapp.web.CleartextGate

/**
 * 远程 DSH 更新的内存态持有者（随首页/Activity 的 ViewModel 生命周期）。
 *
 * 行为契约：
 * - 以 profileId 隔离；只使用调用方传入的已知连接，不保存 token，用连接代次识别授权和凭据变化；
 * - 所有 GET/POST 共用同一个并发信号量（默认 4），同一连接同时最多一个刷新、一个触发和一个轮询；
 * - GET 仅在 [resume]（首页可见/回到前台）与 [syncProfiles] 发现新增/改址连接时发起，重组/滚动不会重复请求；
 * - 任务进行中且处于前台时按 1s → 1.5s → 2s 退避轮询；进入后台立即取消轮询、保留状态；回前台立即重查；
 * - switching 阶段、网络错误、超时、旧网关暂不可用都不算失败，只有服务端任务 failed 才进入 Failed；
 * - 完成/失败的结果保存在可观察的 [notices] 中直到用户关闭；完成时另发一次性
 *   [RemoteUpdateEvent.Completed] 作辅助，并清除蓝点；失败保留 updateAvailable 供蓝点与重试。
 * - 触发被接受（202/409 采用任务）时发 [RemoteUpdateEvent.Started] 供界面立即提示。
 *
 * 状态变更都在锁内同步发布到 StateFlow，网络与解密在 [ioDispatcher] 上执行。
 */
class RemoteUpdateStore(
    private val scope: CoroutineScope,
    private val client: RemoteUpdateClient,
    private val credentials: RemoteUpdateCredentials,
    private val messages: RemoteUpdateMessages,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: (() -> Long)? = null,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val pollStartMs: Long = DEFAULT_POLL_START_MS,
    private val pollStepMs: Long = DEFAULT_POLL_STEP_MS,
    private val pollMaxMs: Long = DEFAULT_POLL_MAX_MS,
    /** 上次进程已关闭的终态任务通知 key（由 ViewModel 从本地偏好设置读入）；不包含 token/URL。 */
    initialAcknowledgedNoticeKeys: Set<String> = emptySet(),
    /** 用户新增关闭确认时回调完整 key 集合，供 ViewModel 持久化到 SharedPreferences。 */
    private val onAcknowledgedNoticeKeysChanged: ((Set<String>) -> Unit)? = null,
) {
    init {
        require(maxConcurrent >= 1) { "maxConcurrent must be positive" }
        require(pollStartMs > 0) { "pollStartMs must be positive" }
        require(pollStepMs >= 0) { "pollStepMs must not be negative" }
        require(pollMaxMs >= pollStartMs) { "pollMaxMs must be >= pollStartMs" }
    }

    private val now: () -> Long = clock ?: { System.currentTimeMillis() }
    private val semaphore = Semaphore(maxConcurrent)
    private val lock = Any()

    private val knownProfiles = LinkedHashMap<String, RemoteUpdateProfile>()
    private val refreshJobs = HashMap<String, Job>()
    private val pollingJobs = HashMap<String, Job>()
    private val postJobs = HashMap<String, Job>()
    /** POST 结果是权威写入；每次写入递增，忽略 POST 前发出的 GET 响应。 */
    private val stateRevisions = HashMap<String, Long>()
    /** 当前可见（RESUMED）的首页组合实例；多个实例时任一在前台即保持轮询。 */
    private val resumedOwners = HashSet<Any>()

    private val _records = MutableStateFlow<Map<String, RemoteUpdateRecord>>(emptyMap())
    val records: StateFlow<Map<String, RemoteUpdateRecord>> = _records.asStateFlow()

    /** 持久结果通知：完成/失败后一直保留到用户关闭、开始新更新或连接凭据被清除。 */
    private val _notices = MutableStateFlow<Map<String, RemoteUpdateNotice>>(emptyMap())
    val notices: StateFlow<Map<String, RemoteUpdateNotice>> = _notices.asStateFlow()
    /** 已关闭的任务通知 key，防止同一 completed/failed 任务被后续 GET 反复重新弹出。 */
    private val acknowledgedNoticeKeys = HashSet<String>(initialAcknowledgedNoticeKeys.filter { it.isNotBlank() })

    private val _events = MutableSharedFlow<RemoteUpdateEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<RemoteUpdateEvent> = _events.asSharedFlow()

    /** 用户关闭某条连接的完成/失败提示；同一任务的后续 GET 与重启后都不再重新创建。 */
    fun dismissNotice(profileId: String) {
        var snapshotToPersist: Set<String>? = null
        synchronized(lock) {
            val notice = _notices.value[profileId] ?: return
            val keys = when (notice) {
                is RemoteUpdateNotice.Completed -> listOf(
                    completedNoticeKey(profileId, notice.version, notice.jobId),
                )
                is RemoteUpdateNotice.Failed -> listOfNotNull(
                    notice.jobId?.takeIf { it.isNotBlank() }?.let { acknowledgedJobKey(profileId, it) },
                )
            }
            var added = false
            for (key in keys) {
                if (acknowledgedNoticeKeys.add(key)) added = true
            }
            _notices.value = _notices.value - profileId
            if (added) snapshotToPersist = acknowledgedNoticeKeys.toSet()
        }
        // 在锁外持久化，避免回调里的 SharedPreferences 写入阻塞状态锁。
        snapshotToPersist?.let { onAcknowledgedNoticeKeysChanged?.invoke(it) }
    }

    // ------------------------------------------------------------ 前台/后台

    /**
     * 首页出现或 App 回到前台：同步用同一 owner 重复调用会被去重；每次都重新 GET 所有有令牌连接，
     * 并为仍在进行中的任务恢复轮询。
     */
    fun resume(owner: Any) {
        val added = synchronized(lock) { resumedOwners.add(owner) }
        if (!added) return
        refreshAll()
        startPollingForUpdating()
    }

    /** App 进入后台或首页不可见：全部前台 owner 都离开后停止轮询；状态保留在内存。 */
    fun pause(owner: Any) {
        val jobsToCancel = synchronized(lock) {
            resumedOwners.remove(owner)
            if (resumedOwners.isNotEmpty()) return
            val jobs = pollingJobs.values.toList()
            pollingJobs.clear()
            jobs
        }
        jobsToCancel.forEach { it.cancel() }
    }

    /** 首页组合销毁：等同暂停并移除该实例的前台标记。 */
    fun detach(owner: Any) = pause(owner)

    /** 停止全部后台工作（ViewModel 清理或测试收尾）；不清空状态。 */
    fun close() {
        val jobs = synchronized(lock) {
            val all = (refreshJobs.values + pollingJobs.values + postJobs.values).toList()
            refreshJobs.clear()
            pollingJobs.clear()
            postJobs.clear()
            resumedOwners.clear()
            all
        }
        jobs.forEach { it.cancel() }
    }

    // ------------------------------------------------------------ 连接同步/清理

    /**
     * 同步当前连接列表：删除连接、改址或凭据被清除时立即丢弃对应状态与在途请求；
     * 新连接/改址连接在首页前台时立即补查。其他字段（名称/收藏/默认等）变化不会触发请求。
     */
    fun syncProfiles(profiles: List<RemoteUpdateProfile>) {
        val next = profiles.filter {
            CleartextGate.allowed(it.baseUrl, it.allowPrivateHttp) && credentials.isCurrent(it)
        }.associateBy { it.id }
        val jobsToCancel = mutableListOf<Job>()
        val toRefresh = mutableListOf<String>()
        synchronized(lock) {
            for ((id, old) in knownProfiles) {
                if (old != next[id]) dropStateLocked(id, jobsToCancel)
            }
            if (resumedOwners.isNotEmpty()) {
                for ((id, profile) in next) if (knownProfiles[id] != profile) toRefresh += id
            }
            knownProfiles.clear()
            knownProfiles.putAll(next)
        }
        jobsToCancel.forEach { it.cancel() }
        toRefresh.forEach { refresh(it) }
    }

    // ------------------------------------------------------------ GET 刷新

    /** 立即刷新所有已知连接；没有保存令牌的连接直接跳过。并发由信号量限制。 */
    fun refreshAll() {
        val ids = synchronized(lock) { knownProfiles.keys.toList() }
        ids.forEach { refresh(it) }
    }

    /** 单条刷新；同一连接已有在途 GET 时去重，不排队第二次。 */
    fun refresh(profileId: String) {
        val profile = synchronized(lock) { knownProfiles[profileId] } ?: return
        if (!credentials.isCurrent(profile)) {
            clearStateForProfile(profileId)
            return
        }
        val job = synchronized(lock) {
            if (knownProfiles[profileId] != profile) return
            if (refreshJobs[profileId]?.isActive == true) return
            val newJob = scope.launch(start = CoroutineStart.LAZY) { runFetch(profile) }
            refreshJobs[profileId] = newJob
            newJob.invokeOnCompletion {
                synchronized(lock) { if (refreshJobs[profileId] === newJob) refreshJobs.remove(profileId) }
            }
            newJob
        }
        job.start()
    }

    private suspend fun runFetch(profile: RemoteUpdateProfile) {
        val profileId = profile.id
        val revision = synchronized(lock) { stateRevisions[profileId] ?: 0L }
        val result = send(profile, revision, client::fetch) ?: return
        handleFetch(profileId, result)
        afterFetch(profileId)
    }

    private fun afterFetch(profileId: String) {
        if (synchronized(lock) { knownProfiles[profileId] } == null) return
        if (stateOf(profileId) is RemoteUpdateState.Updating) startPollingIfNeeded(profileId)
        else stopPolling(profileId)
    }

    // ------------------------------------------------------------ GET 结果

    private fun handleFetch(profileId: String, result: RemoteUpdateFetchResult) {
        val previous = stateOf(profileId)
        val checkedAt = now()
        when (result) {
            is RemoteUpdateFetchResult.Supported -> {
                val snapshot = result.status
                val next = stateFor(snapshot, previous, messages)
                val job = snapshot.job
                val finishedByCurrentChange = previous is RemoteUpdateState.Updating &&
                    job == null && snapshot.current.isNotBlank() &&
                    snapshot.current != previous.currentVersion
                val completedJobId = when {
                    job != null && job.isCompleted -> job.id
                    finishedByCurrentChange -> (previous as RemoteUpdateState.Updating).job.id
                    else -> null
                }
                val completedTarget = job?.target?.takeIf { it.isNotBlank() }
                    ?: previous.latestVersion
                var completedEvent: RemoteUpdateEvent.Completed? = null
                if (previous is RemoteUpdateState.Updating && (job?.isCompleted == true || finishedByCurrentChange)) {
                    val version = snapshot.current.takeIf { it.isNotBlank() }
                        ?: job?.target?.takeIf { it.isNotBlank() }
                        ?: previous.latestVersion
                    completedEvent = RemoteUpdateEvent.Completed(profileId, version)
                }
                updateRecord(profileId, checkedAt, next)
                when {
                    next is RemoteUpdateState.Updating -> clearNotice(profileId)
                    next is RemoteUpdateState.Failed -> recordFailedNotice(
                        profileId = profileId,
                        message = next.message,
                        targetVersion = completedTarget,
                        jobId = next.job?.id,
                    )
                    job != null && job.isCompleted -> recordCompletedNotice(
                        profileId = profileId,
                        version = snapshot.current,
                        targetVersion = completedTarget,
                        jobId = job.id,
                    )
                    finishedByCurrentChange -> recordCompletedNotice(
                        profileId = profileId,
                        version = snapshot.current,
                        targetVersion = completedTarget,
                        jobId = completedJobId,
                    )
                }
                completedEvent?.let { _events.tryEmit(it) }
            }
            else -> {
                if (result is RemoteUpdateFetchResult.Unauthorized) {
                    // 令牌已撤销/无效不是短暂重连：停止轮询并静默退出任务态。
                    updateRecord(profileId, checkedAt, RemoteUpdateState.Unknown)
                } else if (previous is RemoteUpdateState.Updating) {
                    // switching / 网关重启 / 网络超时都是预期内的短暂不可用：
                    // 保持 updating（标记重连中）并继续轮询，绝不显示失败，也不清掉其他状态。
                    updateRecord(profileId, checkedAt, previous.copy(reconnecting = true))
                } else {
                    val next = when (result) {
                        RemoteUpdateFetchResult.Unsupported -> RemoteUpdateState.Unsupported
                        else -> RemoteUpdateState.Unknown
                    }
                    updateRecord(profileId, checkedAt, next)
                }
            }
        }
    }

    private fun stateFor(
        snapshot: RemoteUpdateStatus,
        previous: RemoteUpdateState,
        messages: RemoteUpdateMessages,
    ): RemoteUpdateState {
        val current = snapshot.current.takeIf { it.isNotBlank() } ?: previous.currentVersion
        val latest = snapshot.latest?.takeIf { it.isNotBlank() } ?: previous.latestVersion
        val job = snapshot.job
        return when {
            job != null && job.isActive -> RemoteUpdateState.Updating(
                job = job,
                currentVersion = current,
                latestVersion = latest,
                updateAvailable = snapshot.updateAvailable,
                checkedAt = snapshot.checkedAt,
            )
            job != null && job.isFailed -> RemoteUpdateState.Failed(
                message = job.error?.takeIf { it.isNotBlank() } ?: messages.jobFailed(),
                currentVersion = current,
                latestVersion = latest,
                updateAvailable = snapshot.updateAvailable,
                job = job,
                checkedAt = snapshot.checkedAt,
            )
            snapshot.updateAvailable && !snapshot.latest.isNullOrBlank() -> RemoteUpdateState.Available(
                currentVersion = current,
                latestVersion = snapshot.latest,
                checkedAt = snapshot.checkedAt,
            )
            else -> RemoteUpdateState.UpToDate(
                currentVersion = current,
                latestVersion = latest,
                checkedAt = snapshot.checkedAt,
            )
        }
    }

    // ------------------------------------------------------------ POST 触发

    /**
     * 用户确认后触发更新。只有 Available / Failed（重试）允许；进行中或请求在途时直接忽略，
     * 防止重复 POST。
     */
    fun triggerUpdate(profileId: String) {
        val profile = synchronized(lock) { knownProfiles[profileId] } ?: return
        val state = stateOf(profileId)
        if (state is RemoteUpdateState.Updating) return
        if (state !is RemoteUpdateState.Available && state !is RemoteUpdateState.Failed) return
        if (!credentials.isCurrent(profile)) {
            clearStateForProfile(profileId)
            return
        }
        val job = synchronized(lock) {
            if (knownProfiles[profileId] != profile) return
            if (postJobs[profileId]?.isActive == true) return
            val newJob = scope.launch(start = CoroutineStart.LAZY) { runStart(profile) }
            postJobs[profileId] = newJob
            newJob.invokeOnCompletion {
                synchronized(lock) { if (postJobs[profileId] === newJob) postJobs.remove(profileId) }
            }
            newJob
        }
        job.start()
    }

    private suspend fun runStart(profile: RemoteUpdateProfile) {
        val profileId = profile.id
        val revision = synchronized(lock) { stateRevisions[profileId] ?: 0L }
        val result = send(profile, revision, client::start) ?: return
        // 从这里开始 POST 的响应（包括不确定结果）拥有新的 epoch；POST 前发出的 GET 回来也不能覆盖。
        val postRevision = invalidateFetchesForPost(profileId)
        val previous = stateOf(profileId)
        val checkedAt = now()
        when (result) {
            is RemoteUpdateStartResult.Accepted -> {
                val job = result.job
                if (job != null) {
                    adoptRunningJob(profileId, checkedAt, job, previous)
                } else {
                    // 契约保证 202 带 job；缺失时不能假定成功或失败，用 GET 对账并由服务端状态决定后续。
                    reconcileUncertainStart(profile, postRevision)
                }
            }
            is RemoteUpdateStartResult.Conflict -> {
                val job = result.job
                when {
                    job != null && job.isFailed -> {
                        val failed = failedFromJob(job, previous, messages)
                        updateRecord(profileId, checkedAt, failed)
                        recordFailedNotice(
                            profileId = profileId,
                            message = failed.message,
                            targetVersion = job.target?.takeIf { it.isNotBlank() } ?: previous.latestVersion,
                            jobId = job.id,
                        )
                    }
                    job != null && job.isCompleted -> {
                        updateRecord(
                            profileId, checkedAt,
                            RemoteUpdateState.UpToDate(
                                currentVersion = job.target?.takeIf { it.isNotBlank() } ?: previous.currentVersion,
                                latestVersion = previous.latestVersion ?: job.target,
                                checkedAt = previous.checkedAt,
                            ),
                        )
                        recordCompletedNotice(
                            profileId = profileId,
                            version = job.target?.takeIf { it.isNotBlank() } ?: previous.currentVersion,
                            targetVersion = job.target?.takeIf { it.isNotBlank() } ?: previous.latestVersion,
                            jobId = job.id,
                        )
                    }
                    job != null -> adoptRunningJob(profileId, checkedAt, job, previous)
                    else -> {
                        val message = result.error?.takeIf { it.isNotBlank() } ?: messages.conflict()
                        recordStartFailure(profileId, checkedAt, previous, message, jobId = null)
                    }
                }
            }
            is RemoteUpdateStartResult.UpToDate -> {
                updateRecord(
                    profileId, checkedAt,
                    RemoteUpdateState.UpToDate(
                        currentVersion = result.current ?: previous.currentVersion,
                        latestVersion = result.latest ?: previous.latestVersion,
                        checkedAt = previous.checkedAt,
                    ),
                )
                clearNotice(profileId)
            }
            RemoteUpdateStartResult.Unauthorized -> updateRecord(profileId, checkedAt, RemoteUpdateState.Unknown)
            RemoteUpdateStartResult.Unsupported -> updateRecord(profileId, checkedAt, RemoteUpdateState.Unsupported)
            is RemoteUpdateStartResult.HttpError -> {
                if (result.status in 300..499 && result.status != 408) {
                    // 明确的 4xx/重定向拒绝：服务端没有接受任务。
                    recordStartFailure(profileId, checkedAt, previous, messages.startFailed(), jobId = null)
                } else {
                    reconcileUncertainStart(profile, postRevision)
                }
            }
            RemoteUpdateStartResult.Invalid,
            is RemoteUpdateStartResult.NetworkError -> {
                // 超时/断线/畸形响应可能发生在服务端已接受之后：不落 Failed，用 GET 确认。
                reconcileUncertainStart(profile, postRevision)
            }
        }
        afterFetch(profileId)
    }

    /** 递增权威 epoch，并取消仍可能返回旧状态的 GET（刷新与轮询），但绝不动当前 POST。 */
    private fun invalidateFetchesForPost(profileId: String): Long {
        val jobs = mutableListOf<Job>()
        val revision = synchronized(lock) {
            val next = (stateRevisions[profileId] ?: 0L) + 1L
            stateRevisions[profileId] = next
            refreshJobs.remove(profileId)?.let(jobs::add)
            pollingJobs.remove(profileId)?.let(jobs::add)
            next
        }
        jobs.forEach { it.cancel() }
        return revision
    }

    /** 只有服务端明确拒绝时才写 Failed 并生成失败通知。 */
    private fun recordStartFailure(
        profileId: String,
        checkedAt: Long,
        previous: RemoteUpdateState,
        message: String,
        jobId: String?,
    ) {
        updateRecord(
            profileId, checkedAt,
            RemoteUpdateState.Failed(
                message = message,
                currentVersion = previous.currentVersion,
                latestVersion = previous.latestVersion,
                updateAvailable = previous.updateAvailable,
                job = null,
                checkedAt = previous.checkedAt,
            ),
        )
        recordFailedNotice(
            profileId = profileId,
            message = message,
            targetVersion = previous.latestVersion,
            jobId = jobId,
        )
    }

    /**
     * POST 结果不确定（断线、超时、5xx、畸形响应）：保持旧状态并 GET 对账。
     * 对账 GET 自身遇到临时网络错误也不会误报失败，而是按轮询退避继续；
     * 只有读到任务/明确无任务/认证失效才结束。后台时不发请求，回前台由 resume 的 refresh 接管。
     */
    private suspend fun reconcileUncertainStart(profile: RemoteUpdateProfile, revision: Long) {
        val profileId = profile.id
        var wait = pollStartMs
        while (currentCoroutineContext().isActive) {
            if (!isForeground()) return
            val result = send(profile, revision, client::fetch) ?: return
            when (result) {
                is RemoteUpdateFetchResult.Supported -> {
                    handleFetch(profileId, result)
                    return
                }
                RemoteUpdateFetchResult.Unauthorized -> {
                    updateRecord(profileId, now(), RemoteUpdateState.Unknown)
                    return
                }
                RemoteUpdateFetchResult.Unsupported -> {
                    updateRecord(profileId, now(), RemoteUpdateState.Unsupported)
                    return
                }
                else -> {
                    delay(wait)
                    wait = minOf(pollMaxMs, wait + pollStepMs)
                }
            }
        }
    }

    /** 202 接受或 409 采用进行中任务：清掉旧结果通知、进入进行中并立刻发出“已开始”辅助事件。 */
    private fun adoptRunningJob(
        profileId: String,
        checkedAt: Long,
        job: RemoteUpdateJob,
        previous: RemoteUpdateState,
    ) {
        updateRecord(profileId, checkedAt, updatingFromJob(job, previous))
        clearNotice(profileId)
        _events.tryEmit(
            RemoteUpdateEvent.Started(
                profileId = profileId,
                targetVersion = job.target?.takeIf { it.isNotBlank() } ?: previous.latestVersion,
            ),
        )
    }

    private fun updatingFromJob(job: RemoteUpdateJob, previous: RemoteUpdateState) = RemoteUpdateState.Updating(
        job = job,
        currentVersion = previous.currentVersion ?: job.previous,
        latestVersion = previous.latestVersion ?: job.target,
        updateAvailable = previous.updateAvailable,
        checkedAt = previous.checkedAt,
    )

    private fun failedFromJob(
        job: RemoteUpdateJob,
        previous: RemoteUpdateState,
        messages: RemoteUpdateMessages,
    ) = RemoteUpdateState.Failed(
        message = job.error?.takeIf { it.isNotBlank() } ?: messages.jobFailed(),
        currentVersion = previous.currentVersion ?: job.previous,
        latestVersion = previous.latestVersion ?: job.target,
        updateAvailable = previous.updateAvailable,
        job = job,
        checkedAt = previous.checkedAt,
    )

    // ------------------------------------------------------------ 轮询

    private fun startPollingIfNeeded(profileId: String) {
        val job = synchronized(lock) {
            if (resumedOwners.isEmpty()) return
            if (knownProfiles[profileId] == null) return
            if (_records.value[profileId]?.state !is RemoteUpdateState.Updating) return
            if (pollingJobs[profileId]?.isActive == true) return
            val newJob = scope.launch(start = CoroutineStart.LAZY) { runPoll(profileId) }
            pollingJobs[profileId] = newJob
            newJob.invokeOnCompletion {
                synchronized(lock) { if (pollingJobs[profileId] === newJob) pollingJobs.remove(profileId) }
            }
            newJob
        }
        job.start()
    }

    private fun startPollingForUpdating() {
        val ids = synchronized(lock) {
            _records.value.filterValues { it.state is RemoteUpdateState.Updating }.keys.toList()
        }
        ids.forEach { startPollingIfNeeded(it) }
    }

    private fun stopPolling(profileId: String) {
        val job = synchronized(lock) { pollingJobs.remove(profileId) }
        job?.cancel()
    }

    private suspend fun runPoll(profileId: String) {
        var wait = pollStartMs
        while (currentCoroutineContext().isActive) {
            if (!isForeground()) return
            if (stateOf(profileId) !is RemoteUpdateState.Updating) return
            delay(wait)
            if (!isForeground()) return
            if (stateOf(profileId) !is RemoteUpdateState.Updating) return
            val profile = synchronized(lock) { knownProfiles[profileId] } ?: return
            val revision = synchronized(lock) { stateRevisions[profileId] ?: 0L }
            val result = send(profile, revision, client::fetch) ?: return
            handleFetch(profileId, result)
            if (stateOf(profileId) !is RemoteUpdateState.Updating) return
            wait = minOf(pollMaxMs, wait + pollStepMs)
        }
    }

    // ------------------------------------------------------------ 清理/工具

    /** 当前状态（未知/已清理都视为 Unknown）。 */
    fun stateOf(profileId: String): RemoteUpdateState =
        synchronized(lock) { _records.value[profileId]?.state ?: RemoteUpdateState.Unknown }

    private fun isForeground(): Boolean = synchronized(lock) { resumedOwners.isNotEmpty() }

    // Resolve only after obtaining a slot. Revalidate on the HTTP dispatcher just
    // before the first I/O as well as on return, even if Compose has not caught up.
    private suspend fun <T> send(
        profile: RemoteUpdateProfile,
        revision: Long,
        execute: suspend (RemoteUpdateRequest) -> T,
    ): T? = semaphore.withPermit {
        fun current() = synchronized(lock) {
            knownProfiles[profile.id] == profile &&
                (stateRevisions[profile.id] ?: 0L) == revision && credentials.isCurrent(profile)
        }
        if (!current()) return@withPermit null
        val token = try {
            withContext(ioDispatcher) { credentials.tokenFor(profile) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (!current()) return@withPermit null
        if (token.isNullOrBlank()) {
            clearStateForProfile(profile.id)
            return@withPermit null
        }
        val request = RemoteUpdateRequest(profile, token, ::current)
        request.checkAllowed()
        execute(request).takeIf { currentCoroutineContext().isActive && current() }
    }

    private fun updateRecord(profileId: String, checkedAt: Long, state: RemoteUpdateState) {
        synchronized(lock) {
            if (knownProfiles[profileId] == null) return
            val next = _records.value.toMutableMap()
            next[profileId] = RemoteUpdateRecord(state, checkedAt)
            _records.value = next
        }
    }

    // ------------------------------------------------------------ 持久结果通知

    private fun acknowledgedJobKey(profileId: String, jobId: String): String = "$profileId:job:$jobId"

    private fun completedNoticeKey(profileId: String, version: String?, jobId: String?): String =
        jobId?.takeIf { it.isNotBlank() }?.let { acknowledgedJobKey(profileId, it) }
            ?: "$profileId:completed:${version.orEmpty()}"

    /** 保存“已完成”通知；同一任务不重复覆盖，已关闭的任务不再重建。 */
    private fun recordCompletedNotice(
        profileId: String,
        version: String?,
        targetVersion: String?,
        jobId: String?,
    ) {
        val cleanVersion = version?.takeIf { it.isNotBlank() }
        val cleanTarget = targetVersion?.takeIf { it.isNotBlank() }
        val cleanJob = jobId?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            if (knownProfiles[profileId] == null) return
            val key = completedNoticeKey(profileId, cleanVersion, cleanJob)
            if (acknowledgedNoticeKeys.contains(key)) return
            val existing = _notices.value[profileId]
            if (existing is RemoteUpdateNotice.Completed &&
                existing.jobId == cleanJob && existing.version == cleanVersion &&
                existing.targetVersion == cleanTarget
            ) return
            val next = _notices.value.toMutableMap()
            next[profileId] = RemoteUpdateNotice.Completed(
                profileId = profileId,
                version = cleanVersion,
                targetVersion = cleanTarget,
                jobId = cleanJob,
            )
            _notices.value = next
        }
    }

    /** 保存“失败”通知；同一任务/同一摘要不重复覆盖，已关闭的任务不再重建。 */
    private fun recordFailedNotice(
        profileId: String,
        message: String,
        targetVersion: String?,
        jobId: String?,
    ) {
        val cleanTarget = targetVersion?.takeIf { it.isNotBlank() }
        val cleanJob = jobId?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            if (knownProfiles[profileId] == null) return
            if (cleanJob != null && acknowledgedNoticeKeys.contains(acknowledgedJobKey(profileId, cleanJob))) return
            val existing = _notices.value[profileId]
            if (existing is RemoteUpdateNotice.Failed &&
                existing.jobId == cleanJob && existing.message == message &&
                existing.targetVersion == cleanTarget
            ) return
            val next = _notices.value.toMutableMap()
            next[profileId] = RemoteUpdateNotice.Failed(
                profileId = profileId,
                message = message,
                targetVersion = cleanTarget,
                jobId = cleanJob,
            )
            _notices.value = next
        }
    }

    private fun clearNotice(profileId: String) {
        synchronized(lock) {
            if (_notices.value.containsKey(profileId)) _notices.value = _notices.value - profileId
        }
    }

    /** 丢弃状态与在途工作，但保留 knownProfiles 中该连接的登记。 */
    private fun clearStateForProfile(profileId: String) {
        val jobs = mutableListOf<Job>()
        synchronized(lock) { dropStateLocked(profileId, jobs) }
        jobs.forEach { it.cancel() }
    }

    /** 锁内使用：丢弃状态并收集需要取消的 job（调用方在锁外取消）。 */
    private fun dropStateLocked(profileId: String, jobs: MutableList<Job>) {
        stateRevisions[profileId] = (stateRevisions[profileId] ?: 0L) + 1L
        if (_records.value.containsKey(profileId)) _records.value = _records.value - profileId
        if (_notices.value.containsKey(profileId)) _notices.value = _notices.value - profileId
        refreshJobs.remove(profileId)?.let(jobs::add)
        pollingJobs.remove(profileId)?.let(jobs::add)
        postJobs.remove(profileId)?.let(jobs::add)
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 4
        const val DEFAULT_POLL_START_MS = 1_000L
        const val DEFAULT_POLL_STEP_MS = 500L
        const val DEFAULT_POLL_MAX_MS = 2_000L
    }
}
