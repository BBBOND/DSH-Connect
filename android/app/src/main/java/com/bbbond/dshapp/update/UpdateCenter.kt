package com.bbbond.dshapp.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用级检查更新状态，沿用仓库现有的「进程内 StateFlow 单例」做法（同 ProfileRepository）：
 * 旋转/折叠/改字号等配置变化后状态仍在，不把结果对象塞进 savedInstanceState/Bundle；
 * 网络请求在 IO 线程完成，同一时间只允许一次检查。
 */
object UpdateCenter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)

    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    fun check(currentVersionName: String?) {
        if (!running.compareAndSet(false, true)) return
        _state.value = UpdateUiState.Checking
        scope.launch {
            try {
                _state.value = when (val fetched = GitHubReleaseClient.fetchLatestRelease()) {
                    is GitHubReleaseClient.FetchResult.Success ->
                        UpdateCheck.evaluate(currentVersionName, fetched.release).toUiState()
                    is GitHubReleaseClient.FetchResult.Failure ->
                        UpdateCheckResult.Failed(fetched.kind, fetched.status, fetched.detail).toUiState()
                }
            } catch (error: Exception) {
                // 网络层已兜底；这里保证协程异常不会把状态永久卡在“检查中”。
                _state.value = UpdateCheckResult.Failed(
                    UpdateFailureKind.UNKNOWN,
                    detail = error.javaClass.simpleName,
                ).toUiState()
            } finally {
                running.set(false)
            }
        }
    }
}
