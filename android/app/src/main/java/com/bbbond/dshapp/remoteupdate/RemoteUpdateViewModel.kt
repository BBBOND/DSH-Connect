package com.bbbond.dshapp.remoteupdate

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.store.ProfileRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 首页远程更新状态的 Activity 级 ViewModel 包装：
 * - 状态与轮询随 Activity 生命周期在内存中存活（旋转/折叠/进出工作区不丢，也不重复请求）；
 * - 令牌只从当前获授权的不可变连接快照读出，解密后
 *   交给原生 HTTP 客户端放进 `Authorization` 头，不落盘、不写日志、不拼进 URL；
 * - 首页组合通过 [resume]/[pause]/[detach] 报备前台实例，独立观察连接和凭据变化。
 */
class RemoteUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ProfileRepository.get(application)
    // 只保存“用户已关闭提示”的不透明 key（profileId + jobId/版本），不保存 token、URL 或错误摘要。
    private val noticeAcknowledgements = RemoteUpdateNoticeAcknowledgements(application)
    private val store = RemoteUpdateStore(
        scope = viewModelScope,
        client = HttpRemoteUpdateClient(),
        credentials = RepositoryRemoteUpdateCredentials(repository),
        messages = AndroidRemoteUpdateMessages,
        initialAcknowledgedNoticeKeys = noticeAcknowledgements.load(),
        onAcknowledgedNoticeKeysChanged = noticeAcknowledgements::save,
    )

    val records: StateFlow<Map<String, RemoteUpdateRecord>> = store.records
    val notices: StateFlow<Map<String, RemoteUpdateNotice>> = store.notices
    val events: SharedFlow<RemoteUpdateEvent> = store.events

    init {
        viewModelScope.launch {
            repository.vaultRevision.collect { store.syncProfiles(repository.updateProfiles()) }
        }
    }

    fun resume(owner: Any) = store.resume(owner)
    fun pause(owner: Any) = store.pause(owner)
    fun detach(owner: Any) = store.detach(owner)
    fun refresh(profileId: String) = store.refresh(profileId)
    fun refreshAll() = store.refreshAll()
    fun triggerUpdate(profileId: String) = store.triggerUpdate(profileId)
    fun dismissNotice(profileId: String) = store.dismissNotice(profileId)
    fun stateOf(profileId: String): RemoteUpdateState = store.stateOf(profileId)

    override fun onCleared() {
        store.close()
        super.onCleared()
    }
}

/**
 * 仅持久化“用户已关闭的结果提醒”的不透明 key（profileId + jobId/版本）。
 * 不保存 token、连接地址或错误文本；不受隐藏地址等连接设置影响。
 */
internal class RemoteUpdateNoticeAcknowledgements(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(): Set<String> = try {
        preferences.getStringSet(KEY_ACKNOWLEDGED_NOTICES, emptySet())?.toSet().orEmpty()
    } catch (_: Exception) {
        emptySet()
    }

    fun save(keys: Set<String>) {
        try {
            // 同步提交：用户点“关闭”后立刻杀进程也不丢失这条确认。
            preferences.edit().putStringSet(KEY_ACKNOWLEDGED_NOTICES, HashSet(keys)).commit()
        } catch (_: Exception) {
            // 本地偏好写入失败只影响去重，不影响更新状态与页面显示。
        }
    }

    companion object {
        internal const val PREFERENCES_NAME = "remote_update_notices"
        internal const val KEY_ACKNOWLEDGED_NOTICES = "acknowledged_notice_keys"
    }
}

/** 现有加密凭据 → 设备令牌；解密在 [RemoteUpdateStore] 的 IO 线程上执行。 */
internal class RepositoryRemoteUpdateCredentials(
    private val repository: ProfileRepository,
) : RemoteUpdateCredentials {
    override fun isCurrent(profile: RemoteUpdateProfile) = repository.isCurrent(profile)
    override fun tokenFor(profile: RemoteUpdateProfile) = repository.updateToken(profile)
}

/** 客户端侧失败提示：使用与界面相同的本地化资源。 */
internal object AndroidRemoteUpdateMessages : RemoteUpdateMessages {
    override fun startFailed(): String = AppStrings.get(R.string.remote_update_start_failed)
    override fun conflict(): String = AppStrings.get(R.string.remote_update_conflict)
    override fun jobFailed(): String = AppStrings.get(R.string.remote_update_failed_generic)
}
