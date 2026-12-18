package com.bbbond.dshapp.remoteupdate

/**
 * 远程 DSH 更新（`GET/POST <baseUrl>/__dshctl/v1/dsh/update`）的纯 Kotlin 模型。
 *
 * 这里的类型不依赖 Android，便于 JVM 单元测试。状态只保存在内存中，不写数据库；
 * [RemoteUpdateStatus] / [RemoteUpdateJob] 里的版本号与错误摘要来自网关响应，
 * 不含设备令牌、Cookie 或连接地址。
 */

/** 状态持有者关心的连接信息子集；baseUrl 只用于计算请求地址，不进入 UI。 */
data class RemoteUpdateProfile(
    val id: String,
    val baseUrl: String,
    val allowPrivateHttp: Boolean = false,
    val generation: Long = 0,
)

data class RemoteUpdateJob(
    val id: String,
    /** queued / staging / switching / completed / failed。解析时已校验，不会出现其他值。 */
    val state: String,
    val target: String? = null,
    val previous: String? = null,
    val updated: Boolean? = null,
    val restarted: Boolean? = null,
    val error: String? = null,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
) {
    val isActive: Boolean get() = state in ACTIVE_STATES
    val isCompleted: Boolean get() = state == STATE_COMPLETED
    val isFailed: Boolean get() = state == STATE_FAILED

    companion object {
        const val STATE_QUEUED = "queued"
        const val STATE_STAGING = "staging"
        const val STATE_SWITCHING = "switching"
        const val STATE_COMPLETED = "completed"
        const val STATE_FAILED = "failed"
        val ACTIVE_STATES: Set<String> = setOf(STATE_QUEUED, STATE_STAGING, STATE_SWITCHING)
        val ALL_STATES: Set<String> = ACTIVE_STATES + setOf(STATE_COMPLETED, STATE_FAILED)
    }
}

/** 已通过 `protocol == 1 && supported == true` 校验的网关状态。 */
data class RemoteUpdateStatus(
    val protocol: Int = 1,
    val current: String,
    val channel: String? = null,
    val latest: String? = null,
    val updateAvailable: Boolean = false,
    val checkedAt: Long? = null,
    val job: RemoteUpdateJob? = null,
)

/**
 * 每条连接的更新状态。
 *
 * - [Unknown]：尚未检查、网络失败、401 或无法解析；静默，不显示蓝点或更新项。
 * - [Unsupported]：旧网关 / 普通 DSH Web / 明确 `supported=false`。
 * - [UpToDate]：已是最新，或最近任务已完成（完成后蓝点消失）。
 * - [Available]：网关报告当前渠道有更新。
 * - [Updating]：任务 queued / staging / switching；不显示蓝点，菜单显示进行中。
 * - [Failed]：服务端任务失败或本地请求失败；保留更新可用信息与可重试入口。
 */
sealed interface RemoteUpdateState {
    val currentVersion: String? get() = null
    val latestVersion: String? get() = null
    val updateAvailable: Boolean get() = false
    val isUpdating: Boolean get() = false
    /** 服务端上次成功检查时间（unix 秒）；客户端请求时间另见 [RemoteUpdateRecord.lastCheckedAt]。 */
    val checkedAt: Long? get() = null

    /** 仅“确实有可用更新”时显示蓝点；进行中不显示，失败但仍有更新时保留。 */
    val showsUpdateBadge: Boolean get() = false

    data object Unknown : RemoteUpdateState

    data object Unsupported : RemoteUpdateState

    data class UpToDate(
        override val currentVersion: String? = null,
        override val latestVersion: String? = null,
        override val checkedAt: Long? = null,
    ) : RemoteUpdateState

    data class Available(
        override val currentVersion: String? = null,
        override val latestVersion: String,
        override val checkedAt: Long? = null,
    ) : RemoteUpdateState {
        override val updateAvailable: Boolean get() = true
        override val showsUpdateBadge: Boolean get() = true
    }

    data class Updating(
        val job: RemoteUpdateJob,
        override val currentVersion: String? = null,
        override val latestVersion: String? = null,
        override val updateAvailable: Boolean = false,
        override val checkedAt: Long? = null,
        /** 最近一次轮询遇到超时/断网/网关暂不可用，仍在退避重连；不算失败。 */
        val reconnecting: Boolean = false,
    ) : RemoteUpdateState {
        override val isUpdating: Boolean get() = true
    }

    data class Failed(
        val message: String,
        override val currentVersion: String? = null,
        override val latestVersion: String? = null,
        override val updateAvailable: Boolean = false,
        val job: RemoteUpdateJob? = null,
        override val checkedAt: Long? = null,
    ) : RemoteUpdateState {
        override val showsUpdateBadge: Boolean get() = updateAvailable
    }
}

/** 一条连接的状态与上次请求时间（epoch 毫秒，来自客户端时钟）。 */
data class RemoteUpdateRecord(
    val state: RemoteUpdateState = RemoteUpdateState.Unknown,
    val lastCheckedAt: Long? = null,
)

/**
 * 保存在 Store 中的持久结果通知（每个连接最多一条）：完成或失败后一直保留到用户关闭、
 * 开始下一次更新，或该连接被删除/改址/清除凭据。与一次性 [RemoteUpdateEvent] 不同，
 * 重组、切到后台再回来或首页重建后仍然可见；[jobId] 用于同一任务的去重和关闭后不再复发。
 */
sealed interface RemoteUpdateNotice {
    val profileId: String
    val targetVersion: String?
    val jobId: String?

    data class Completed(
        override val profileId: String,
        val version: String? = null,
        override val targetVersion: String? = null,
        override val jobId: String? = null,
    ) : RemoteUpdateNotice

    data class Failed(
        override val profileId: String,
        val message: String,
        override val targetVersion: String? = null,
        override val jobId: String? = null,
    ) : RemoteUpdateNotice
}

/**
 * 一次性 UI 提示事件（辅助）：[Started] 用于确认后立即弹 Snackbar；[Completed] 保留给
 * 已完成通知的观察者/兼容测试。持久可见性由 [RemoteUpdateNotice] 状态保证，界面不依赖事件。
 */
sealed interface RemoteUpdateEvent {
    data class Started(val profileId: String, val targetVersion: String?) : RemoteUpdateEvent
    data class Completed(val profileId: String, val version: String?) : RemoteUpdateEvent
}

/** 只读加密凭据的抽象；真实实现只把 token 放在内存 Authorization 头，不记录日志。 */
interface RemoteUpdateCredentials {
    /** 是否保存了设备令牌；不解密、不返回凭据。 */
    fun isCurrent(profile: RemoteUpdateProfile): Boolean

    /** 解密并返回设备令牌；没有或解密失败返回 null。实现方不得记录返回值。 */
    fun tokenFor(profile: RemoteUpdateProfile): String?
}

/** 客户端侧失败提示的本地化文案来源（测试可注入纯字符串）。 */
interface RemoteUpdateMessages {
    fun startFailed(): String
    fun conflict(): String
    fun jobFailed(): String
}
