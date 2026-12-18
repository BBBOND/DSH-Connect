package com.bbbond.dshapp.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.displayName
import kotlin.jvm.JvmOverloads

/** 分屏阵列上限：1 个主窗 + 3 个小窗。 */
const val WORKSPACE_MAX_SECONDARIES = 3
const val WORKSPACE_MAX_WINDOWS = 1 + WORKSPACE_MAX_SECONDARIES

/** 主窗在 [WorkspaceSlot.slot] 里的占位值；小窗槽位为 0..2。 */
const val WORKSPACE_PRIMARY_SLOT = -1

/** 一个工作区窗口：profileId 决定 WebView 会话，slot 决定在小窗栏中的位置。 */
data class WorkspaceSlot(
    val profileId: String,
    val slot: Int,
    val addedSeq: Long,
)

/**
 * 分屏阵列的纯数据模型：有序的 1 主窗 + 至多 3 个小窗。
 *
 * - 小窗槽位固定为 0..2，移除后槽位空出，下一次加入优先填回空槽；
 * - 阵列满时替换 `addedSeq` 最小（最旧）的小窗，新窗口占用它的槽位；
 * - 主窗与任意小窗交换只改角色与槽位，不改 profileId，因此不会重建 WebView。
 * - 主窗可以是“连接主页”（`primary == null` 且仍有小窗）：点空槽把原主窗存入该槽、
 *   主窗回到主页；点已占用槽把该槽提升为主窗、槽位变空。
 */
data class WorkspaceArray(
    val primary: WorkspaceSlot? = null,
    val secondaries: List<WorkspaceSlot> = emptyList(),
    val nextSeq: Long = 1L,
) {
    val windowCount: Int get() = (if (primary != null) 1 else 0) + secondaries.size

    val orderedIds: List<String>
        get() = listOfNotNull(primary?.profileId) + secondaries.sortedBy { it.slot }.map { it.profileId }

    fun contains(profileId: String): Boolean =
        primary?.profileId == profileId || secondaries.any { it.profileId == profileId }

    fun isPrimary(profileId: String): Boolean = primary?.profileId == profileId

    fun secondary(profileId: String): WorkspaceSlot? = secondaries.firstOrNull { it.profileId == profileId }

    /** 主窗当前显示连接主页（没有 WebView 主窗，但阵列仍在运行）。 */
    val mainIsHome: Boolean get() = primary == null

    /** 规范化槽位：去重、按槽位排序、补齐 nextSeq，保证后续替换顺序稳定。 */
    fun normalized(maxSecondaries: Int = WORKSPACE_MAX_SECONDARIES): WorkspaceArray {
        val seen = mutableSetOf<String>()
        val normalizedPrimary = primary
            ?.takeIf { it.profileId.isNotBlank() && seen.add(it.profileId) }
            ?.copy(slot = WORKSPACE_PRIMARY_SLOT)
        val usedSlots = mutableSetOf<Int>()
        val normalizedSecondaries = secondaries
            .sortedWith(compareBy({ it.slot }, { it.addedSeq }))
            .mapNotNull { slot ->
                if (slot.profileId.isBlank() || slot.profileId in seen) return@mapNotNull null
                val assigned = when {
                    slot.slot in 0 until maxSecondaries && slot.slot !in usedSlots -> slot.slot
                    else -> (0 until maxSecondaries).firstOrNull { it !in usedSlots } ?: return@mapNotNull null
                }
                seen += slot.profileId
                usedSlots += assigned
                slot.copy(slot = assigned)
            }
        val maxSeq = listOfNotNull(
            normalizedPrimary?.addedSeq,
            normalizedSecondaries.maxOfOrNull { it.addedSeq },
        ).maxOrNull() ?: 0L
        return WorkspaceArray(
            primary = normalizedPrimary,
            secondaries = normalizedSecondaries.sortedBy { it.slot },
            nextSeq = maxOf(nextSeq, maxSeq + 1, 1L),
        )
    }

    /** 是否直连模式允许加入阵列（VPN 门禁连接第一版不入阵）。 */
    fun allowsJoin(mode: ConnectionMode): Boolean = mode == ConnectionMode.direct
}

enum class WorkspaceAddOutcome { AddedPrimary, AddedSecondary, ExistingPrimary, ExistingSecondary, ReplacedSecondary }

data class WorkspaceAddResult(
    val array: WorkspaceArray,
    val outcome: WorkspaceAddOutcome,
    val evictedProfileId: String? = null,
    val slot: Int? = null,
)

enum class WorkspaceRemovedRole { None, Primary, Secondary }

data class WorkspaceRemoveResult(
    val array: WorkspaceArray,
    val removed: WorkspaceRemovedRole,
)

fun WorkspaceArray.add(
    profileId: String,
    preferSlot: Int? = null,
    maxSecondaries: Int = WORKSPACE_MAX_SECONDARIES,
    sideOnly: Boolean = false,
): WorkspaceAddResult {
    val base = normalized(maxSecondaries)
    if (base.primary?.profileId == profileId) {
        return WorkspaceAddResult(base, WorkspaceAddOutcome.ExistingPrimary)
    }
    val existing = base.secondary(profileId)
    if (existing != null) {
        // 已在小窗里的连接再次“添加到分屏”：切为主窗（仍不新增实例）。
        return WorkspaceAddResult(base.swapPrimary(profileId), WorkspaceAddOutcome.ExistingSecondary, slot = existing.slot)
    }
    val seq = base.nextSeq
    if (base.primary == null && !sideOnly) {
        val next = base.copy(
            primary = WorkspaceSlot(profileId, WORKSPACE_PRIMARY_SLOT, seq),
            nextSeq = seq + 1,
        )
        return WorkspaceAddResult(next, WorkspaceAddOutcome.AddedPrimary)
    }
    val usedSlots = base.secondaries.map { it.slot }.toSet()
    val freeSlots = (0 until maxSecondaries).filter { it !in usedSlots }
    if (freeSlots.isNotEmpty()) {
        val slot = preferSlot?.takeIf { it in freeSlots } ?: freeSlots.first()
        val next = base.copy(
            secondaries = (base.secondaries + WorkspaceSlot(profileId, slot, seq)).sortedBy { it.slot },
            nextSeq = seq + 1,
        )
        return WorkspaceAddResult(next, WorkspaceAddOutcome.AddedSecondary, slot = slot)
    }
    // 阵列已满：替换最旧（addedSeq 最小）的小窗，新窗口落入它的槽位。
    val evicted = base.secondaries.minByOrNull { it.addedSeq } ?: return WorkspaceAddResult(base, WorkspaceAddOutcome.ExistingPrimary)
    val next = base.copy(
        secondaries = base.secondaries.map { slot ->
            if (slot.slot == evicted.slot) WorkspaceSlot(profileId, slot.slot, seq) else slot
        }.sortedBy { it.slot },
        nextSeq = seq + 1,
    )
    return WorkspaceAddResult(
        array = next,
        outcome = WorkspaceAddOutcome.ReplacedSecondary,
        evictedProfileId = evicted.profileId,
        slot = evicted.slot,
    )
}

/**
 * 主窗是连接主页时往小窗栏加窗口：优先填 [preferSlot]（必须空着），否则填第一个空槽；
 * 已满则替换最旧小窗。主窗是 WebView 时沿用 [add]。
 */
fun WorkspaceArray.addToSide(
    profileId: String,
    preferSlot: Int? = null,
): WorkspaceAddResult = add(profileId, preferSlot, sideOnly = true)

/** 先为新连接分配空槽或替换最旧小窗，再交换角色，保留各窗口原有加入顺序。 */
fun WorkspaceArray.openInMain(profileId: String): WorkspaceAddResult {
    val result = add(profileId)
    return result.copy(array = result.array.swapPrimary(profileId))
}

/**
 * 点空槽：把当前主窗原样存进该槽（恰好是该槽），主窗改显连接主页；已有小窗不动。
 * 主窗本来就是主页、槽位被占用或槽位越界时不做任何改动。
 */
fun WorkspaceArray.movePrimaryToSlot(slot: Int, maxSecondaries: Int = WORKSPACE_MAX_SECONDARIES): WorkspaceArray {
    val base = normalized(maxSecondaries)
    val current = base.primary ?: return base
    if (slot !in 0 until maxSecondaries) return base
    if (base.secondaries.any { it.slot == slot }) return base
    return base.copy(
        primary = null,
        secondaries = (base.secondaries + current.copy(slot = slot)).sortedBy { it.slot },
    )
}

/**
 * 点已占用的小窗：主窗是 WebView 时交换角色与槽位；主窗是主页时该小窗提升为主窗、槽位变空。
 */
fun WorkspaceArray.swapPrimary(profileId: String): WorkspaceArray {
    val base = normalized()
    val target = base.secondary(profileId) ?: return base
    val currentPrimary = base.primary ?: return base.copy(
        primary = target.copy(slot = WORKSPACE_PRIMARY_SLOT),
        secondaries = base.secondaries - target,
    )
    val nextPrimary = target.copy(slot = WORKSPACE_PRIMARY_SLOT)
    val nextSecondaries = base.secondaries
        .map { slot ->
            if (slot.profileId == profileId) currentPrimary.copy(slot = target.slot) else slot
        }
        .sortedBy { it.slot }
    return base.copy(primary = nextPrimary, secondaries = nextSecondaries)
}

fun WorkspaceArray.remove(profileId: String): WorkspaceRemoveResult {
    val base = normalized()
    if (base.primary?.profileId == profileId) {
        val promoted = base.secondaries.minByOrNull { it.addedSeq }
        val next = base.copy(
            primary = promoted?.copy(slot = WORKSPACE_PRIMARY_SLOT),
            secondaries = base.secondaries.filterNot { it.profileId == promoted?.profileId },
        ).normalized()
        return WorkspaceRemoveResult(next, WorkspaceRemovedRole.Primary)
    }
    if (base.secondaries.any { it.profileId == profileId }) {
        val next = base.copy(secondaries = base.secondaries.filterNot { it.profileId == profileId }).normalized()
        return WorkspaceRemoveResult(next, WorkspaceRemovedRole.Secondary)
    }
    return WorkspaceRemoveResult(base, WorkspaceRemovedRole.None)
}

/** 丢弃已被删除的连接；主窗被删时由最旧小窗顶上，空阵列由调用方退出分屏。 */
fun WorkspaceArray.restrictTo(validIds: Set<String>, maxSecondaries: Int = WORKSPACE_MAX_SECONDARIES): WorkspaceArray {
    val base = normalized(maxSecondaries)
    val hadPrimary = base.primary != null
    var primary = base.primary?.takeIf { it.profileId in validIds }
    val secondaries = base.secondaries
        .filter { it.profileId in validIds && it.profileId != primary?.profileId }
        .toMutableList()
    // 只有“原主窗被删”才由最旧小窗顶上；主窗本来就是连接主页时保持主页。
    if (hadPrimary && primary == null && secondaries.isNotEmpty()) {
        val promoted = secondaries.minByOrNull { it.addedSeq }!!
        primary = promoted.copy(slot = WORKSPACE_PRIMARY_SLOT)
        secondaries.removeAll { it.profileId == promoted.profileId }
    }
    return base.copy(primary = primary, secondaries = secondaries).normalized(maxSecondaries)
}

/** 顶部列表/主页里一行连接在当前阵列中的角色；未打开的连接是 [Closed]，不得标成小窗。 */
enum class WorkspaceRowRole { Primary, Secondary, Closed }

fun workspaceRowRole(array: WorkspaceArray, profileId: String): WorkspaceRowRole = when {
    array.primary?.profileId == profileId -> WorkspaceRowRole.Primary
    array.secondaries.any { it.profileId == profileId } -> WorkspaceRowRole.Secondary
    else -> WorkspaceRowRole.Closed
}

/** 持久化快照：只保存“分屏是否运行”+ 窗口 id 排列；不保存页面内容、URL 或凭据。 */
data class PersistedWorkspace(
    val active: Boolean = false,
    val array: WorkspaceArray = WorkspaceArray(),
    val mode: WorkspaceDisplayMode = WorkspaceDisplayMode.Split,
)

/** 上次实际展示工作区的方式；冷启动恢复时不能一律回到分屏。 */
enum class WorkspaceDisplayMode { Split, Fullscreen, List }

interface WorkspaceStore {
    fun read(): PersistedWorkspace
    fun write(persisted: PersistedWorkspace)
}

/**
 * 分屏阵列与开关的本地偏好。
 *
 * 只存 profileId 的排列与开关位；不存 URL、Token 或 Cookie。页面状态依赖各会话自身的
 * WebView Profile / Cookie 恢复机制。
 */
class SharedPreferencesWorkspaceStore(context: Context) : WorkspaceStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): PersistedWorkspace {
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return PersistedWorkspace(active = false)
        val primaryId = prefs.getString(KEY_PRIMARY, null)?.takeIf { it.isNotBlank() }
        val slotIds = prefs.getString(KEY_SLOTS, null)?.split(SEPARATOR).orEmpty()
        val ageOrder = prefs.getString(KEY_AGE_ORDER, null)?.split(SEPARATOR).orEmpty()
        val ages = ageOrder.mapIndexedNotNull { index, id ->
            id.takeIf { it.isNotBlank() }?.let { it to (index + 1L) }
        }.toMap()
        var fallbackSeq = (ages.values.maxOrNull() ?: 0L) + 1L
        val secondaries = (0 until WORKSPACE_MAX_SECONDARIES).mapNotNull { slot ->
            val id = slotIds.getOrNull(slot)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            WorkspaceSlot(id, slot, ages[id] ?: fallbackSeq++)
        }
        val mode = when (prefs.getString(KEY_DISPLAY_MODE, null)) {
            MODE_FULLSCREEN -> WorkspaceDisplayMode.Fullscreen
            MODE_LIST -> WorkspaceDisplayMode.List
            else -> WorkspaceDisplayMode.Split
        }
        val array = WorkspaceArray(
            primary = primaryId?.let { WorkspaceSlot(it, WORKSPACE_PRIMARY_SLOT, ages[it] ?: fallbackSeq++) },
            secondaries = secondaries,
            nextSeq = fallbackSeq,
        ).normalized()
        // primary 为空但仍有小窗 = 主窗显示连接主页（运行中），不是空阵列。
        if (array.windowCount == 0) return PersistedWorkspace(active = false)
        return PersistedWorkspace(active = true, array = array, mode = mode)
    }

    override fun write(persisted: PersistedWorkspace) {
        val array = persisted.array.normalized()
        if (!persisted.active || array.windowCount == 0) {
            prefs.edit().clear().apply()
            return
        }
        val slots = (0 until WORKSPACE_MAX_SECONDARIES).map { slot ->
            array.secondaries.firstOrNull { it.slot == slot }?.profileId ?: ""
        }.joinToString(SEPARATOR)
        val ageOrder = (listOfNotNull(array.primary) + array.secondaries)
            .sortedBy { it.addedSeq }
            .joinToString(SEPARATOR) { it.profileId }
        prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_PRIMARY, array.primary?.profileId.orEmpty())
            .putString(KEY_SLOTS, slots)
            .putString(KEY_AGE_ORDER, ageOrder)
            .putString(
                KEY_DISPLAY_MODE,
                when (persisted.mode) {
                    WorkspaceDisplayMode.Split -> MODE_SPLIT
                    WorkspaceDisplayMode.Fullscreen -> MODE_FULLSCREEN
                    WorkspaceDisplayMode.List -> MODE_LIST
                },
            )
            .apply()
    }

    companion object {
        const val PREFS_NAME = "workspace_split"
        private const val KEY_ACTIVE = "split_active"
        private const val KEY_PRIMARY = "primary_profile_id"
        private const val KEY_SLOTS = "secondary_profile_ids"
        private const val KEY_AGE_ORDER = "window_age_order"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val MODE_SPLIT = "split"
        private const val MODE_FULLSCREEN = "fullscreen"
        private const val MODE_LIST = "list"
        private const val SEPARATOR = "\u001F"

        /** 测试/诊断：清空分屏持久化状态（只清偏好，不动连接库）。 */
        fun clear(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}

/** 内存压力策略：主窗永远实时，低内存时对副窗调用 onPause 并显示暂停角标。 */
object WorkspaceMemoryPolicy {
    /**
     * 只把“运行中内存紧张”级别视为降级信号；UI_HIDDEN / BACKGROUND 只是切后台提示，
     * MODERATE 在流畅设备上过于敏感，避免误伤实时预览。
     */
    fun shouldDegradeSecondary(level: Int): Boolean = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        -> true
        else -> level > ComponentCallbacks2.TRIM_MEMORY_COMPLETE
    }
}

/**
 * 工作区管理器（ViewModel 生命周期）：
 * - 脱离单个 NavHost 页面持有分屏阵列、主窗选择、分屏显示态与内存降级态；
 * - 四窗 WebView 实例由根级 [WorkspaceHost] 以 profileId 为稳定 key 常驻组合，切换只改几何；
 * - 只有直连模式连接可加入阵列；VPN 门禁连接拒绝并提示；
 * - 阵列与开关持久化到 [WorkspaceStore]，冷启动恢复排列。
 */
class WorkspaceManager @JvmOverloads constructor(
    application: Application,
    private val store: WorkspaceStore = SharedPreferencesWorkspaceStore(application),
) : AndroidViewModel(application), ComponentCallbacks2 {

    /** 分屏阵列（主窗 + 小窗）；非分屏运行态为空。 */
    var array by mutableStateOf(WorkspaceArray())
        private set

    /** 分屏阵列是否在运行（即使当前回到连接列表，阵列与被隐藏的窗口仍存活）。 */
    var splitActive by mutableStateOf(false)
        private set

    /** 分屏布局当前是否可见；false 时主窗可全屏显示。 */
    var splitVisible by mutableStateOf(false)
        private set

    /** 非分屏运行时的全屏工作区 profileId；分屏运行时为空（主窗来自阵列）。 */
    var fullscreenId by mutableStateOf<String?>(null)
        private set

    /** 收到低内存信号后副窗降级标记；主窗永远实时。 */
    var memoryTrimmed by mutableStateOf(false)
        private set

    /** 一次性提示（用法/替换/限制/小窗操作被抑制），由根容器以 Toast 呈现后消费。 */
    var message by mutableStateOf<String?>(null)
        private set

    private var knownNames: Map<String, String> = emptyMap()
    private var knownModes: Map<String, ConnectionMode> = emptyMap()
    private var knownUrls: Map<String, String> = emptyMap()
    private var callbacksRegistered = false
    private val credentialVersions = androidx.compose.runtime.mutableStateMapOf<String, Int>()

    fun credentialVersion(id: String): Int = credentialVersions[id] ?: 0

    // 保存后可能在同一帧重开相同 id，单靠移出阵列无法保证旧 WebView 被释放。
    fun invalidateCredentials(id: String) {
        if (contains(id) || fullscreenId == id) {
            credentialVersions[id] = credentialVersion(id) + 1
            if (!splitVisible && fullscreenId == null) dropWindow(id)
        }
    }

    /**
     * 远程更新完成后的用户主动「重新加载工作区」：只重建该连接已打开的 WebView 实例，
     * 不动其他分屏窗口、不改阵列/角色，也不在后台自动触发。
     */
    fun reloadAfterUpdate(id: String) {
        if (contains(id) || fullscreenId == id) {
            credentialVersions[id] = credentialVersion(id) + 1
        }
    }

    init {
        val persisted = store.read()
        if (persisted.active) {
            val restored = persisted.array.normalized()
            if (restored.windowCount > 0) {
                array = restored
                splitActive = true
                when {
                    persisted.mode == WorkspaceDisplayMode.Fullscreen && restored.primary != null -> {
                        splitVisible = false
                        fullscreenId = restored.primary.profileId
                    }
                    persisted.mode == WorkspaceDisplayMode.List -> {
                        splitVisible = false
                        fullscreenId = null
                    }
                    else -> {
                        splitVisible = true
                        fullscreenId = null
                    }
                }
            }
        }
        callbacksRegistered = runCatching {
            application.registerComponentCallbacks(this)
            true
        }.getOrDefault(false)
        WorkspaceTestHooks.attach(this)
    }

    override fun onCleared() {
        if (callbacksRegistered) {
            runCatching { getApplication<Application>().unregisterComponentCallbacks(this) }
        }
        WorkspaceTestHooks.detach(this)
        super.onCleared()
    }

    // ---- 查询 -------------------------------------------------------------

    /** 主窗对应的连接 id。 */
    val primaryId: String? get() = array.primary?.profileId

    /** 主窗当前显示连接主页（阵列仍在运行，窗口都在小窗槽位里）。 */
    val mainIsHome: Boolean get() = splitActive && array.primary == null

    /** 运行中的窗口总数；0 表示没有分屏阵列。 */
    val windowCount: Int get() = if (splitActive) array.windowCount else 0

    /** 窗口是否属于分屏阵列。 */
    fun contains(profileId: String): Boolean = array.contains(profileId)

    fun modeOf(profileId: String): ConnectionMode = knownModes[profileId] ?: ConnectionMode.direct

    // ---- 生命周期入口 -----------------------------------------------------

    /**
     * 打开单个全屏工作区。非分屏状态下与旧行为一致：同一时刻只有一个工作区。
     * 分屏阵列运行中：直连连接加入/切为主窗并保持阵列运行；VPN 连接则结束阵列后单独全屏打开。
     */
    fun openFullScreen(profileId: String, mode: ConnectionMode) {
        if (splitActive) {
            if (mode != ConnectionMode.direct) {
                closeSplitArray()
                fullscreenId = profileId
                return
            }
            val result = array.add(profileId)
            notifyEvicted(result.evictedProfileId)
            array = result.array.swapPrimary(profileId)
            splitVisible = false
            fullscreenId = array.primary?.profileId ?: profileId
            persist()
        } else {
            fullscreenId = profileId
            splitVisible = false
        }
    }

    /**
     * 从当前全屏工作区进入分屏：当前连接成为主窗并出现空槽。
     * 只接受直连连接；VPN 门禁连接返回 false 并给出提示。
     */
    fun enterSplit(profileId: String, mode: ConnectionMode): Boolean {
        if (mode != ConnectionMode.direct) {
            message = AppStrings.get(R.string.workspace_split_direct_only)
            return false
        }
        val result = array.add(profileId)
        notifyEvicted(result.evictedProfileId)
        array = result.array.swapPrimary(profileId)
        splitActive = true
        splitVisible = true
        fullscreenId = null
        persist()
        return true
    }

    /**
     * 从连接列表“添加到分屏”：加入下一个空槽；阵列满时替换最旧小窗并提示；
     * 已在小窗中的连接再次添加会切为主窗。
     */
    fun addToSplit(profileId: String, mode: ConnectionMode, preferSlot: Int? = null): Boolean {
        if (mode != ConnectionMode.direct) {
            message = AppStrings.get(R.string.workspace_split_direct_only)
            return false
        }
        // 主窗是连接主页时分屏已在运行：新连接只进小窗栏（优先指定空槽），主窗继续显示主页。
        val result = if (splitActive && array.primary == null) {
            array.addToSide(profileId, preferSlot)
        } else {
            array.add(profileId, preferSlot)
        }
        notifyEvicted(result.evictedProfileId)
        array = result.array
        splitActive = true
        splitVisible = true
        fullscreenId = null
        persist()
        return true
    }

    /** 点击小窗：与主窗交换位置，其余小窗位置不变。 */
    fun swapPrimary(profileId: String) {
        if (!splitActive) return
        val next = array.swapPrimary(profileId)
        if (next == array) return
        array = next
        if (splitVisible) fullscreenId = null else fullscreenId = next.primary?.profileId
        persist()
    }

    /**
     * 点击空槽：把当前主窗（实时 WebView）存进恰好这个槽，主窗改显连接主页；分屏保持可见。
     * 主窗已是主页或该槽被占用时返回 false（由 UI 决定是否弹出选择器）。
     */
    fun movePrimaryToSlot(slot: Int): Boolean {
        if (!splitActive) return false
        val next = array.movePrimaryToSlot(slot)
        if (next == array) return false
        array = next
        splitVisible = true
        fullscreenId = null
        persist()
        return true
    }

    /**
     * 顶部列表/主窗主页里点开一个连接：已在阵列中则提升为主窗（零重载）；
     * 未打开的新连接进入主窗，原主窗保留到空槽（阵列满时替换最旧小窗并提示）。
     * 只接受直连连接，VPN 门禁连接只提示、阵列不变。
     */
    fun openInMain(profileId: String, mode: ConnectionMode): Boolean {
        if (mode != ConnectionMode.direct) {
            message = AppStrings.get(R.string.workspace_split_direct_only)
            return false
        }
        if (!splitActive) {
            openFullScreen(profileId, mode)
            return true
        }
        val result = array.openInMain(profileId)
        notifyEvicted(result.evictedProfileId)
        if (result.array == array) {
            if (splitVisible) fullscreenId = null
            return true
        }
        array = result.array
        splitVisible = true
        fullscreenId = null
        persist()
        return true
    }

    /** 移除小窗（向外划出）：释放该窗口，槽位恢复为“+”。主窗不可由此移除。 */
    fun removeFromSplit(profileId: String) {
        if (!splitActive) return
        val result = array.remove(profileId)
        if (result.removed != WorkspaceRemovedRole.Secondary) return
        array = result.array
        if (array.windowCount == 0) {
            closeSplitArray()
        } else {
            if (fullscreenId != null) fullscreenId = array.primary?.profileId
            persist()
        }
    }

    /**
     * 连接登录态被清理后丢弃它在阵列里仍存活的窗口（可能正隐藏或停在旧页面）：
     * 窗口移出组合即销毁 WebView，下次打开会重新加载，绝不复活旧页面。主窗被丢弃时最旧小窗顶上。
     */
    fun dropWindow(profileId: String) {
        if (!splitActive || !array.contains(profileId)) return
        val result = array.remove(profileId)
        if (result.removed == WorkspaceRemovedRole.None) return
        array = result.array
        if (array.windowCount == 0) {
            closeSplitArray()
            return
        }
        if (fullscreenId != null) fullscreenId = array.primary?.profileId
        persist()
    }

    /** 退出分屏到主窗全屏：其余窗口继续运行（隐藏），阵列保留。 */
    fun exitSplit() {
        if (!splitVisible) return
        splitVisible = false
        memoryTrimmed = false
        fullscreenId = array.primary?.profileId
        persist()
    }

    /** 从连接列表的状态条回到分屏视图。 */
    fun showSplitFromList(): Boolean {
        if (!splitActive || array.windowCount == 0) return false
        splitVisible = true
        fullscreenId = null
        persist()
        return true
    }

    /**
     * 从工作区“确认返回”到连接列表：
     * - 分屏阵列运行中：保留阵列与窗口实例（由根容器离屏保活），列表显示运行状态条；
     * - 非分屏：释放唯一工作区（沿用原销毁行为）。
     */
    fun closeWorkspaceToConnections() {
        splitVisible = false
        memoryTrimmed = false
        if (splitActive && array.windowCount > 0) {
            fullscreenId = null
            persist()
        } else {
            fullscreenId = null
        }
    }

    /** 关闭整个分屏阵列（含全部窗口）。 */
    fun closeSplitArray() {
        array = WorkspaceArray()
        splitActive = false
        splitVisible = false
        fullscreenId = null
        memoryTrimmed = false
        persist()
    }

    // ---- 网络/内存事件 ----------------------------------------------------

    override fun onTrimMemory(level: Int) {
        if (!splitActive || array.secondaries.isEmpty()) return
        if (WorkspaceMemoryPolicy.shouldDegradeSecondary(level)) memoryTrimmed = true
    }

    override fun onLowMemory() {
        if (splitActive && array.secondaries.isNotEmpty()) memoryTrimmed = true
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    /** 仅测试/诊断：模拟内存警告与恢复。 */
    fun setMemoryTrimmedForTesting(value: Boolean) {
        memoryTrimmed = value
    }

    // ---- 提示与协调 -------------------------------------------------------

    /** 小窗内触发了被抑制的交互（权限、文件选择、下载等）时回报提示。 */
    fun reportInactiveInteraction() {
        message = AppStrings.get(R.string.workspace_split_switch_to_main_first)
    }

    fun consumeMessage() {
        message = null
    }

    /**
     * 以连接库当前状态校正已恢复的阵列：丢弃已删除的连接；空阵列则退出分屏。
     * 同时刷新名称/模式缓存，用于替换提示与直连校验。
     */
    fun reconcile(profiles: List<ConnectionProfile>) {
        val previousUrls = knownUrls
        knownNames = profiles.associate { it.id to it.displayName(true) }
        knownModes = profiles.associate { it.id to it.connectionMode }
        knownUrls = profiles.associate { it.id to it.baseUrl }
        val addressChanged = profiles.filter { profile ->
            previousUrls[profile.id]?.let { it != profile.baseUrl } == true
        }.map { it.id }
        if (!splitActive && array.windowCount == 0) {
            addressChanged.forEach(::invalidateCredentials)
            return
        }
        val restricted = array.restrictTo(profiles.filter { it.connectionMode == ConnectionMode.direct }.map { it.id }.toSet())
        if (restricted != array) array = restricted
        if (array.windowCount == 0) {
            if (splitActive || splitVisible) {
                splitActive = false
                splitVisible = false
                fullscreenId = null
                memoryTrimmed = false
                persist()
            }
        } else if (splitActive) {
            if (fullscreenId != null) fullscreenId = array.primary?.profileId
            persist()
        }
        // 首次 reconcile 没有旧地址，或只改名称/收藏时不会触发；改址必须更换旧页面实例。
        addressChanged.forEach(::invalidateCredentials)
    }

    private fun notifyEvicted(evictedProfileId: String?) {
        if (evictedProfileId == null) return
        val name = knownNames[evictedProfileId] ?: evictedProfileId
        message = AppStrings.get(R.string.workspace_split_replaced_oldest, name)
    }

    private fun persist() {
        val mode = when {
            splitVisible -> WorkspaceDisplayMode.Split
            fullscreenId != null -> WorkspaceDisplayMode.Fullscreen
            else -> WorkspaceDisplayMode.List
        }
        store.write(
            PersistedWorkspace(
                active = splitActive && array.windowCount > 0,
                array = array.normalized(),
                mode = mode,
            ),
        )
    }
}

/** 仅测试/诊断：访问当前 Activity 的 [WorkspaceManager] 并模拟系统内存事件。 */
object WorkspaceTestHooks {
    @Volatile
    private var attached: WorkspaceManager? = null

    internal fun attach(manager: WorkspaceManager) {
        attached = manager
    }

    internal fun detach(manager: WorkspaceManager) {
        if (attached === manager) attached = null
    }

    fun current(): WorkspaceManager? = attached

    /** 在调用线程（应为主线程）向当前管理器投递与 ComponentCallbacks2 相同的 onTrimMemory。 */
    fun simulateTrimMemory(level: Int): Boolean {
        val manager = attached ?: return false
        manager.setMemoryTrimmedForTesting(false)
        manager.onTrimMemory(level)
        return true
    }
}
