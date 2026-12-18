package com.bbbond.dshapp.ui

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.test.core.app.ApplicationProvider
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 分屏阵列纯模型契约：加入、交换、移除、容量替换与持久化解码。 */
class WorkspaceArrayTest {

    private fun WorkspaceArray.secondaryIds() = secondaries.sortedBy { it.slot }.map { it.profileId }
    private fun WorkspaceArray.slotOf(id: String) = secondaries.firstOrNull { it.profileId == id }?.slot

    @Test
    fun addFillsPrimaryThenFirstFreeSecondarySlots() {
        var array = WorkspaceArray()
        val first = array.add("a")
        assertEquals(WorkspaceAddOutcome.AddedPrimary, first.outcome)
        array = first.array
        assertEquals("a", array.primary?.profileId)
        assertEquals(emptyList<String>(), array.secondaryIds())

        val added = listOf("b", "c", "d").map { array.add(it).also { result -> array = result.array } }
        assertEquals(List(3) { WorkspaceAddOutcome.AddedSecondary }, added.map { it.outcome })
        assertEquals(listOf(0, 1, 2), added.map { it.slot })
        assertEquals(listOf("b", "c", "d"), array.secondaryIds())
        assertEquals(listOf("a", "b", "c", "d"), array.orderedIds)
        assertEquals(4, array.windowCount)
    }

    @Test
    fun addExistingPrimaryIsNoOp_andExistingSecondaryBecomesPrimary() {
        var array = WorkspaceArray().add("a").array.add("b").array.add("c").array
        val primaryAgain = array.add("a")
        assertEquals(WorkspaceAddOutcome.ExistingPrimary, primaryAgain.outcome)
        assertEquals(array, primaryAgain.array)

        val promote = array.add("c")
        assertEquals(WorkspaceAddOutcome.ExistingSecondary, promote.outcome)
        assertEquals("c", promote.array.primary?.profileId)
        // c 原来的槽位 1 交给被换下来的 a；b 保持槽位 0，其余小窗位置不变。
        assertEquals(listOf("b", "a"), promote.array.secondaryIds())
        assertEquals(0, promote.array.slotOf("b"))
        assertEquals(1, promote.array.slotOf("a"))
        assertEquals(3, promote.array.windowCount)
        assertNull(promote.evictedProfileId)
        assertEquals(array, promote.array.swapPrimary("a"))
    }

    @Test
    fun swapPrimaryExchangesRolesWithoutChangingSetOrOtherSlots() {
        val array = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        val swapped = array.swapPrimary("c")
        assertEquals("c", swapped.primary?.profileId)
        assertEquals(listOf("c", "b", "a", "d"), swapped.orderedIds)
        assertEquals(array.slotOf("b"), swapped.slotOf("b"))
        assertEquals(array.slotOf("d"), swapped.slotOf("d"))
        assertEquals(array.slotOf("c"), swapped.slotOf("a"))
        assertEquals(array.windowCount, swapped.windowCount)
        assertTrue(swapped.contains("c"))
        // 再切回原主窗：完全还原。
        assertEquals(array, swapped.swapPrimary("a"))
    }

    @Test
    fun removeSecondaryFreesItsSlot_andNextAddReusesIt() {
        var array = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        val removed = array.remove("c")
        assertEquals(WorkspaceRemovedRole.Secondary, removed.removed)
        array = removed.array
        assertEquals(listOf("a", "b", "d"), array.orderedIds)
        assertNull(array.slotOf("c"))
        // 被移除的槽位 1 空出成为“+”占位；其余小窗不挪位。
        assertEquals(2, array.slotOf("d"))

        val added = array.add("e")
        assertEquals(WorkspaceAddOutcome.AddedSecondary, added.outcome)
        assertEquals(1, added.slot)
        assertEquals(listOf("b", "e", "d"), added.array.secondaryIds())
        assertNull(added.evictedProfileId)
    }

    @Test
    fun addingWhenFullReplacesOldestSecondaryAndReusesItsSlot() {
        var array = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        val result = array.add("e")
        assertEquals(WorkspaceAddOutcome.ReplacedSecondary, result.outcome)
        assertEquals("b", result.evictedProfileId)
        assertEquals(0, result.slot)
        array = result.array
        assertEquals("a", array.primary?.profileId)
        assertEquals(listOf("e", "c", "d"), array.secondaryIds())
        assertEquals(4, array.windowCount)
    }

    @Test
    fun oldestIsJudgedByAddAgeNotSlotIndex() {
        var array = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        // 移除最早加入的小窗 b，再补进 e：e 占 0 号槽但比 c/d 更新。
        array = array.remove("b").array
        array = array.add("e").array
        assertEquals(listOf("e", "c", "d"), array.secondaryIds())
        val result = array.add("f")
        // 最旧的是 c（槽位 1），而不是槽位更靠前的 e。
        assertEquals("c", result.evictedProfileId)
        assertEquals(1, result.slot)
        assertEquals(listOf("e", "f", "d"), result.array.secondaryIds())
    }

    @Test
    fun removePrimaryPromotesOldestSecondary() {
        val array = WorkspaceArray().add("a").array.add("b").array.add("c").array
        val removed = array.remove("a")
        assertEquals(WorkspaceRemovedRole.Primary, removed.removed)
        assertEquals("b", removed.array.primary?.profileId)
        assertEquals(listOf("c"), removed.array.secondaryIds())
        // 其余小窗保持自身槽位；被提升的小窗空出的槽位成为“+”占位。
        assertEquals(1, removed.array.slotOf("c"))
    }

    @Test
    fun removeUnknownIsNoOp() {
        val array = WorkspaceArray().add("a").array.add("b").array
        val removed = array.remove("zzz")
        assertEquals(WorkspaceRemovedRole.None, removed.removed)
        assertEquals(array, removed.array)
    }

    @Test
    fun restrictToDropsDeletedProfiles_andPromotesOldestRemaining() {
        val array = WorkspaceArray().add("a").array.add("b").array.add("c").array
        val withoutPrimary = array.restrictTo(setOf("b", "c"))
        assertEquals("b", withoutPrimary.primary?.profileId)
        assertEquals(listOf("c"), withoutPrimary.secondaryIds())
        val empty = array.restrictTo(emptySet())
        assertNull(empty.primary)
        assertTrue(empty.secondaries.isEmpty())
    }

    @Test
    fun normalizedDeduplicatesAndRepairsSlots() {
        val broken = WorkspaceArray(
            primary = WorkspaceSlot("a", 5, 3),
            secondaries = listOf(
                WorkspaceSlot("b", 2, 1),
                WorkspaceSlot("b", 1, 2),
                WorkspaceSlot("c", 2, 3),
                WorkspaceSlot("a", 0, 4),
                WorkspaceSlot("d", 9, 5),
            ),
            nextSeq = 1,
        )
        val fixed = broken.normalized()
        assertEquals(WORKSPACE_PRIMARY_SLOT, fixed.primary?.slot)
        // b 保留槽位 1，c 保留槽位 2；冲突的 d 补进空出的 0 号槽。
        assertEquals(listOf("d", "b", "c"), fixed.secondaryIds())
        assertEquals(listOf(0, 1, 2), fixed.secondaries.map { it.slot })
        assertTrue(fixed.nextSeq >= 6)
    }
}

/** 持久化编解码：只保存开关与 profileId 排列，不保存内容/凭据。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspacePersistenceTest {
    private val context: android.content.Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun storeRoundTripsActiveAndSlotOrder() {
        SharedPreferencesWorkspaceStore.clear(context)
        val store = SharedPreferencesWorkspaceStore(context)
        assertFalse(store.read().active)

        val array = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        val swapped = array.swapPrimary("c").remove("d").array.add("e").array
        store.write(PersistedWorkspace(active = true, array = swapped))

        val restored = store.read()
        assertTrue(restored.active)
        assertEquals("c", restored.array.primary?.profileId)
        assertEquals(listOf("b", "a", "e"), restored.array.secondaries.sortedBy { it.slot }.map { it.profileId })
        assertEquals(listOf(0, 1, 2), restored.array.secondaries.sortedBy { it.slot }.map { it.slot })
        assertEquals(4, restored.array.windowCount)

        store.write(PersistedWorkspace(active = false))
        assertFalse(store.read().active)
        SharedPreferencesWorkspaceStore.clear(context)
    }

    @Test
    fun storeClearsWhenPrimaryMissingEvenIfActive() {
        SharedPreferencesWorkspaceStore.clear(context)
        val store = SharedPreferencesWorkspaceStore(context)
        store.write(PersistedWorkspace(active = true, array = WorkspaceArray()))
        assertFalse(store.read().active)
        SharedPreferencesWorkspaceStore.clear(context)
    }

    @Test
    fun storeRoundTripsDisplayMode_andLegacyDataDefaultsToSplit() {
        SharedPreferencesWorkspaceStore.clear(context)
        val store = SharedPreferencesWorkspaceStore(context)
        val array = WorkspaceArray().add("a").array.add("b").array
        for (mode in WorkspaceDisplayMode.entries) {
            store.write(PersistedWorkspace(active = true, array = array, mode = mode))
            val restored = store.read()
            assertTrue(restored.active)
            assertEquals(mode, restored.mode)
            assertEquals(listOf("a", "b"), restored.array.orderedIds)
        }

        // 旧版本没有 display_mode/window_age_order：仍能读取阵列，并沿用原先“恢复分屏”的语义。
        SharedPreferencesWorkspaceStore.clear(context)
        context.getSharedPreferences(SharedPreferencesWorkspaceStore.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("split_active", true)
            .putString("primary_profile_id", "a")
            .putString("secondary_profile_ids", "b")
            .commit()
        val legacy = store.read()
        assertTrue(legacy.active)
        assertEquals(WorkspaceDisplayMode.Split, legacy.mode)
        assertEquals(listOf("a", "b"), legacy.array.orderedIds)
        SharedPreferencesWorkspaceStore.clear(context)
    }

    @Test
    fun ageOrderSurvivesRestart_soFullReplacementEvictsActuallyOldestSecondary() {
        SharedPreferencesWorkspaceStore.clear(context)
        val store = SharedPreferencesWorkspaceStore(context)
        // a(主窗) 最早；b@0 是第二个加入；移除 b 后 e 补进槽 0，因此实际最旧的小窗是槽 1 的 c。
        val array = WorkspaceArray()
            .add("a").array
            .add("b").array
            .add("c").array
            .add("d").array
            .remove("b").array
            .add("e").array
        assertEquals(listOf("e", "c", "d"), array.secondaries.sortedBy { it.slot }.map { it.profileId })
        store.write(PersistedWorkspace(active = true, array = array, mode = WorkspaceDisplayMode.Split))

        val restored = store.read().array
        val c = restored.secondary("c")!!
        val e = restored.secondary("e")!!
        assertTrue("恢复后 c 仍比补回槽 0 的 e 更早加入", c.addedSeq < e.addedSeq)

        val next = restored.add("f")
        assertEquals(WorkspaceAddOutcome.ReplacedSecondary, next.outcome)
        assertEquals("c", next.evictedProfileId)
        assertEquals(listOf("a", "e", "f", "d"), next.array.orderedIds)
        SharedPreferencesWorkspaceStore.clear(context)
    }
}

private class MemoryWorkspaceStore(
    var persisted: PersistedWorkspace = PersistedWorkspace(),
) : WorkspaceStore {
    override fun read(): PersistedWorkspace = persisted
    override fun write(persisted: PersistedWorkspace) {
        this.persisted = persisted
    }
}

private fun profile(id: String, name: String, mode: ConnectionMode = ConnectionMode.direct): ConnectionProfile =
    ConnectionProfile(
        id = id,
        name = name,
        baseUrl = "https://$id.example.test/ui/",
        connectionMode = mode,
        createdAt = "2026-11-17T00:00:00Z",
        updatedAt = "2026-11-17T00:00:00Z",
    )

/** 工作区管理器（ViewModel 生命周期）契约：角色、容量替换、拒绝 VPN、恢复与内存降级。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceManagerTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val profiles = listOf(
        profile("a", "甲"),
        profile("b", "乙"),
        profile("c", "丙"),
        profile("d", "丁"),
        profile("e", "戊"),
        profile("vpn", "隧道", ConnectionMode.tailscale),
    )

    private fun manager(store: MemoryWorkspaceStore = MemoryWorkspaceStore()): WorkspaceManager =
        WorkspaceManager(app, store).also { it.reconcile(profiles) }

    @Test
    fun enterSplitStartsWithCurrentWorkspaceAsPrimaryAndEmptySlots() {
        val store = MemoryWorkspaceStore()
        val manager = manager(store)
        assertTrue(manager.enterSplit("a", ConnectionMode.direct))
        assertTrue(manager.splitActive)
        assertTrue(manager.splitVisible)
        assertEquals("a", manager.primaryId)
        assertEquals(listOf("a"), manager.array.orderedIds)
        assertTrue(manager.array.secondaries.isEmpty())
        assertEquals("a", store.persisted.array.primary?.profileId)
        assertTrue(store.persisted.active)
    }

    @Test
    fun addToSplitFillsNextEmptySlot_andPromotesExistingSecondary() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        assertTrue(manager.addToSplit("b", ConnectionMode.direct))
        assertTrue(manager.addToSplit("c", ConnectionMode.direct))
        assertEquals(listOf("a", "b", "c"), manager.array.orderedIds)
        // 再次“添加到分屏”已在小窗的连接：切为主窗。
        assertTrue(manager.addToSplit("c", ConnectionMode.direct))
        assertEquals("c", manager.primaryId)
        assertEquals(listOf("c", "b", "a"), manager.array.orderedIds)
        assertNull(manager.message)
    }

    @Test
    fun capacityFullReplacesOldestSecondary_andReportsReplacedName() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        manager.addToSplit("d", ConnectionMode.direct)
        assertEquals(listOf("a", "b", "c", "d"), manager.array.orderedIds)
        assertTrue(manager.addToSplit("e", ConnectionMode.direct))
        assertEquals(listOf("a", "e", "c", "d"), manager.array.orderedIds)
        val expected = AppStrings.get(R.string.workspace_split_replaced_oldest, "乙")
        assertEquals(expected, manager.message)
        assertTrue(manager.message!!.contains("乙"))
        // 被替换的窗口就是最早加入的小窗 b 所在的 0 号槽。
        assertEquals(0, manager.array.secondary("e")?.slot)
    }

    @Test
    fun vpnGateConnectionsAreRejectedWithPrompt_andArrayUnchanged() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        val before = manager.array
        assertFalse(manager.addToSplit("vpn", ConnectionMode.tailscale))
        assertEquals(before, manager.array)
        assertEquals(AppStrings.get(R.string.workspace_split_direct_only), manager.message)
        manager.consumeMessage()
        assertNull(manager.message)

        assertFalse(manager.addToSplit("vpn", ConnectionMode.systemVpn))
        assertEquals(before, manager.array)
        assertEquals(AppStrings.get(R.string.workspace_split_direct_only), manager.message)
        manager.consumeMessage()

        // 从全屏入口进入分屏同样拒绝 VPN 连接。
        assertFalse(manager.enterSplit("vpn", ConnectionMode.tailscale))
        assertEquals(before, manager.array)
        assertEquals(AppStrings.get(R.string.workspace_split_direct_only), manager.message)
    }

    @Test
    fun swapPrimaryChangesRolesOnly_andKeepsOtherWindowsInPlace() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        manager.swapPrimary("c")
        assertEquals("c", manager.primaryId)
        assertEquals(listOf("c", "b", "a"), manager.array.orderedIds)
        assertEquals(1, manager.array.secondary("a")?.slot)
        manager.swapPrimary("zzz")
        assertEquals("c", manager.primaryId)
    }

    @Test
    fun removeSecondaryFreesSlotAndRejectsPrimaryRemoval() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        manager.removeFromSplit("b")
        assertEquals(listOf("a", "c"), manager.array.orderedIds)
        assertNull(manager.array.secondary("b"))
        // 主窗不能由小窗移除路径关闭。
        manager.removeFromSplit("a")
        assertEquals("a", manager.primaryId)
        assertTrue(manager.splitActive)
        // 新窗口补进 b 空出的 0 号槽。
        manager.addToSplit("d", ConnectionMode.direct)
        assertEquals(0, manager.array.secondary("d")?.slot)
        manager.removeFromSplit("c")
        manager.removeFromSplit("d")
        assertEquals(listOf("a"), manager.array.orderedIds)
        assertTrue(manager.splitActive)
    }

    @Test
    fun exitSplitKeepsArrayRunning_andListStatusCanReturnToSplit() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.exitSplit()
        assertTrue(manager.splitActive)
        assertFalse(manager.splitVisible)
        assertEquals("a", manager.primaryId)
        assertEquals("a", manager.fullscreenId)
        assertEquals(listOf("a", "b"), manager.array.orderedIds)

        assertTrue(manager.showSplitFromList())
        assertTrue(manager.splitVisible)
        assertEquals("a", manager.primaryId)
        assertEquals(listOf("a", "b"), manager.array.orderedIds)
    }

    @Test
    fun closeToConnectionsKeepsArrayWhenSplitRunning_butReleasesSingleWorkspace() {
        val manager = manager()
        // 非分屏：返回列表释放唯一全屏工作区（沿用旧行为）。
        manager.openFullScreen("a", ConnectionMode.direct)
        assertEquals("a", manager.fullscreenId)
        manager.closeWorkspaceToConnections()
        assertNull(manager.fullscreenId)
        assertFalse(manager.splitActive)

        // 分屏运行中：返回列表保留阵列（窗口由根容器离屏保活），状态条可返回。
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.closeWorkspaceToConnections()
        assertTrue(manager.splitActive)
        assertFalse(manager.splitVisible)
        assertNull(manager.fullscreenId)
        assertEquals(listOf("a", "b"), manager.array.orderedIds)
        assertTrue(manager.showSplitFromList())
    }

    @Test
    fun coldStartRestoresArrayAndLastFullscreenModeFromStore() {
        val store = MemoryWorkspaceStore()
        val first = manager(store)
        first.enterSplit("a", ConnectionMode.direct)
        first.addToSplit("b", ConnectionMode.direct)
        first.addToSplit("c", ConnectionMode.direct)
        first.swapPrimary("c")
        first.exitSplit()
        assertTrue(store.persisted.active)
        assertEquals("c", store.persisted.array.primary?.profileId)
        assertEquals(WorkspaceDisplayMode.Fullscreen, store.persisted.mode)

        // 退出分屏后主窗全屏：进程重建仍应恢复全屏，而不是擅自回到分屏。
        val restored = manager(store)
        assertTrue(restored.splitActive)
        assertFalse(restored.splitVisible)
        assertEquals("c", restored.fullscreenId)
        assertEquals("c", restored.primaryId)
        assertEquals(listOf("c", "b", "a"), restored.array.orderedIds)

        // 主动回到分屏后，再冷启动才恢复分屏视图。
        assertTrue(restored.showSplitFromList())
        assertEquals(WorkspaceDisplayMode.Split, store.persisted.mode)
        val splitRestored = manager(store)
        assertTrue(splitRestored.splitVisible)
        assertNull(splitRestored.fullscreenId)

        // 关闭整个阵列后持久化清空，下次冷启动不再恢复。
        splitRestored.closeSplitArray()
        assertFalse(splitRestored.splitActive)
        assertFalse(store.persisted.active)
        val third = manager(store)
        assertFalse(third.splitActive)
        assertFalse(third.splitVisible)
        assertNull(third.primaryId)
    }

    @Test
    fun coldStartRestoresListModeWithoutOpeningDefaultAndKeepsHiddenArray() {
        val store = MemoryWorkspaceStore()
        val first = manager(store)
        first.enterSplit("a", ConnectionMode.direct)
        first.addToSplit("b", ConnectionMode.direct)
        // 返回连接列表：阵列继续运行但主窗/分屏都不显示。
        first.closeWorkspaceToConnections()
        assertEquals(WorkspaceDisplayMode.List, store.persisted.mode)

        val restored = manager(store)
        assertTrue(restored.splitActive)
        assertFalse(restored.splitVisible)
        assertNull(restored.fullscreenId)
        assertEquals(listOf("a", "b"), restored.array.orderedIds)
    }

    @Test
    fun nonSplitFullScreenIsNotPersisted() {
        val store = MemoryWorkspaceStore()
        val manager = manager(store)
        manager.openFullScreen("a", ConnectionMode.direct)
        assertFalse(store.persisted.active)
        val restored = manager(store)
        assertFalse(restored.splitActive)
        assertFalse(restored.splitVisible)
    }

    @Test
    fun reconcileDropsDeletedConnections_andClearsEmptyArray() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        // 删除主窗 a：最旧的小窗 b 顶上主窗。
        manager.reconcile(profiles.filterNot { it.id == "a" })
        assertEquals("b", manager.primaryId)
        assertEquals(listOf("b", "c"), manager.array.orderedIds)
        assertTrue(manager.splitActive)
        // 其余连接全部被删除：退出分屏并清空持久化。
        manager.reconcile(emptyList())
        assertFalse(manager.splitActive)
        assertFalse(manager.splitVisible)
        assertNull(manager.primaryId)
        assertTrue(manager.array.orderedIds.isEmpty())
    }

    @Test
    fun openFullScreenWhileSplitRunningJoinsDirectProfile_andVpnEndsArray() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.openFullScreen("c", ConnectionMode.direct)
        // 直连连接加入阵列并切为主窗；分屏仍运行但切回全屏显示。
        assertTrue(manager.splitActive)
        assertFalse(manager.splitVisible)
        assertEquals("c", manager.primaryId)
        assertEquals("c", manager.fullscreenId)
        assertEquals(listOf("c", "b", "a"), manager.array.orderedIds)

        // VPN 门禁连接不能入阵：结束分屏阵列，单独打开它的全屏 VPN 工作区。
        manager.openFullScreen("vpn", ConnectionMode.tailscale)
        assertFalse(manager.splitActive)
        assertTrue(manager.array.orderedIds.isEmpty())
        assertEquals("vpn", manager.fullscreenId)
    }

    @Test
    fun memoryPolicyOnlyDegradesOnRunningLowLevels() {
        assertFalse(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(WorkspaceMemoryPolicy.shouldDegradeSecondary(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))

        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        val store = MemoryWorkspaceStore()
        val fresh = manager(store)
        fresh.enterSplit("a", ConnectionMode.direct)
        fresh.addToSplit("b", ConnectionMode.direct)
        fresh.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertFalse(fresh.memoryTrimmed)
        fresh.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(fresh.memoryTrimmed)
        // 切换主窗后仍处内存降级模式：新主窗实时，其他窗口仍为副窗（降级由角色决定）。
        fresh.swapPrimary("b")
        assertTrue(fresh.memoryTrimmed)
        assertEquals("b", fresh.primaryId)
        // 退出分屏（主窗全屏）清除降级态。
        fresh.exitSplit()
        assertFalse(fresh.memoryTrimmed)
    }

    @Test
    fun inactiveInteractionPromptMessage() {
        val manager = manager()
        manager.reportInactiveInteraction()
        assertEquals(AppStrings.get(R.string.workspace_split_switch_to_main_first), manager.message)
        manager.consumeMessage()
        assertNull(manager.message)
    }

    @Test
    fun simulateTrimHookReachesAttachedManager() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(WorkspaceTestHooks.simulateTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertNotNull(WorkspaceTestHooks.current())
        assertTrue(manager.memoryTrimmed)
    }
}

/** 新交互（主窗可为连接主页）纯模型契约。 */
class WorkspaceHomeMainArrayTest {

    private fun WorkspaceArray.slotPairs() = secondaries.sortedBy { it.slot }.map { it.slot to it.profileId }

    @Test
    fun movePrimaryToSlotStoresExactSlot_andShowsHomeWithoutTouchingOtherWindows() {
        val array = WorkspaceArray().add("a").array.add("b").array
        assertEquals("a", array.primary?.profileId)
        val moved = array.movePrimaryToSlot(2)
        assertNull(moved.primary)
        assertTrue(moved.mainIsHome)
        // 恰好存在 2 号槽；原有 b 仍在 0 号槽。
        assertEquals(listOf(0 to "b", 2 to "a"), moved.slotPairs())
        assertEquals(2, moved.windowCount)

        // 已占用槽、越界槽、主窗已是主页时都不动。
        assertEquals(array, array.movePrimaryToSlot(0))
        assertEquals(array, array.movePrimaryToSlot(-1))
        assertEquals(array, array.movePrimaryToSlot(3))
        assertEquals(moved, moved.movePrimaryToSlot(1))
    }

    @Test
    fun promoteFromHomeMainEmptiesTheSlot_andWebViewMainStillSwaps() {
        val home = WorkspaceArray().add("a").array.add("b").array.add("c").array
        assertEquals(listOf(0 to "b", 1 to "c"), home.slotPairs())
        val withHome = home.movePrimaryToSlot(2)
        assertEquals(listOf(0 to "b", 1 to "c", 2 to "a"), withHome.slotPairs())

        // 主窗是主页：点 c 所在槽 → c 提升为主窗，1 号槽变空，其余槽位不动。
        val promoted = withHome.swapPrimary("c")
        assertEquals("c", promoted.primary?.profileId)
        assertEquals(listOf(0 to "b", 2 to "a"), promoted.slotPairs())
        assertFalse(promoted.mainIsHome)

        // 主窗是 WebView：与原交换逻辑一致（c ↔ a，1 号槽变 c）。
        val swapped = promoted.swapPrimary("a")
        assertEquals("a", swapped.primary?.profileId)
        assertEquals(listOf(0 to "b", 2 to "c"), swapped.slotPairs())
        assertEquals(promoted, swapped.swapPrimary("c"))
        assertEquals(promoted, promoted.swapPrimary("不存在"))
    }

    @Test
    fun openInMainKeepsPreviousPrimaryInAFreeSlot_andReplacesOldestWhenFull() {
        val array = WorkspaceArray().add("a").array.add("b").array
        val opened = array.openInMain("c")
        assertEquals(WorkspaceAddOutcome.AddedSecondary, opened.outcome)
        assertEquals("c", opened.array.primary?.profileId)
        assertNull(opened.evictedProfileId)
        assertEquals(1, opened.slot)
        // 原主窗 a 保留到第一个空槽（1 号），原有小窗 b 不动。
        assertEquals(listOf(0 to "b", 1 to "a"), opened.array.slotPairs())

        // 已打开的小窗：只提升（不改窗口集合、不新建）。
        val promoted = opened.array.openInMain("b")
        assertEquals(WorkspaceAddOutcome.ExistingSecondary, promoted.outcome)
        assertEquals("b", promoted.array.primary?.profileId)
        assertEquals(0, promoted.array.secondary("c")?.slot)
        assertEquals(WorkspaceAddOutcome.ExistingPrimary, promoted.array.openInMain("b").outcome)
        assertEquals(opened.array, promoted.array.openInMain("c").array)

        // 阵列满：新连接进主窗，原主窗接替最旧小窗的槽位，最旧小窗被替换并报告。
        val full = WorkspaceArray().add("a").array.add("b").array.add("c").array.add("d").array
        val replaced = full.openInMain("e")
        assertEquals(WorkspaceAddOutcome.ReplacedSecondary, replaced.outcome)
        assertEquals("b", replaced.evictedProfileId)
        assertEquals("e", replaced.array.primary?.profileId)
        assertEquals(listOf(0 to "a", 1 to "c", 2 to "d"), replaced.array.slotPairs())
    }

    @Test
    fun openInMainFromHomeReplacesHomeWithoutDemotingAnything() {
        val home = WorkspaceArray().add("a").array.add("b").array.movePrimaryToSlot(2)
        assertNull(home.primary)
        val opened = home.openInMain("c")
        assertEquals("c", opened.array.primary?.profileId)
        assertEquals(listOf(0 to "b", 2 to "a"), opened.array.slotPairs())
        assertNull(opened.evictedProfileId)
    }

    @Test
    fun addToSideWithHomeMainRespectsPreferSlot_andReplacesOldestWhenFull() {
        val home = WorkspaceArray().add("a").array.add("b").array.movePrimaryToSlot(2)
        val added = home.addToSide("c", preferSlot = 1)
        assertEquals(WorkspaceAddOutcome.AddedSecondary, added.outcome)
        assertEquals(1, added.slot)
        assertNull(added.array.primary)
        assertEquals(listOf(0 to "b", 1 to "c", 2 to "a"), added.array.slotPairs())

        // 指定槽被占用时退回第一个空槽，不覆盖别人。
        val fallback = home.addToSide("c", preferSlot = 0)
        assertEquals(1, fallback.slot)

        // b@0、c@1、a@2 已满：再添加替换最旧小窗 a（最早加入，虽在最后一槽）。
        val replaced = added.array.addToSide("d")
        assertEquals(WorkspaceAddOutcome.ReplacedSecondary, replaced.outcome)
        assertEquals("a", replaced.evictedProfileId)
        assertNull(replaced.array.primary)
        assertEquals(listOf(0 to "b", 1 to "c", 2 to "d"), replaced.array.slotPairs())
    }

    @Test
    fun restrictToKeepsHomeMain_whenPrimaryWasAlreadyHome() {
        val home = WorkspaceArray().add("a").array.add("b").array.add("c").array.movePrimaryToSlot(2)
        val restricted = home.restrictTo(setOf("a", "c"))
        assertNull(restricted.primary)
        assertEquals(listOf(1 to "c", 2 to "a"), restricted.slotPairs())
        // 主窗被删时仍由最旧小窗顶上（原行为）。
        val full = WorkspaceArray().add("a").array.add("b").array.add("c").array
        assertEquals("b", full.restrictTo(setOf("b", "c")).primary?.profileId)
    }

    @Test
    fun rowRoleMarksOnlyOpenWindows_andUnopenedIsNeverSecondary() {
        val array = WorkspaceArray().add("a").array.add("b").array
        assertEquals(WorkspaceRowRole.Primary, workspaceRowRole(array, "a"))
        assertEquals(WorkspaceRowRole.Secondary, workspaceRowRole(array, "b"))
        assertEquals(WorkspaceRowRole.Closed, workspaceRowRole(array, "e"))
        val home = array.movePrimaryToSlot(2)
        assertEquals(WorkspaceRowRole.Secondary, workspaceRowRole(home, "a"))
        assertEquals(WorkspaceRowRole.Secondary, workspaceRowRole(home, "b"))
        assertEquals(WorkspaceRowRole.Closed, workspaceRowRole(home, "e"))
    }

    @Test
    fun openingExistingSideFromHomePromotesWithoutDuplication() {
        val home = WorkspaceArray().add("a").array.movePrimaryToSlot(2)
        val opened = home.openInMain("a").array
        assertEquals("a", opened.primary?.profileId)
        assertTrue(opened.secondaries.isEmpty())
    }

    @Test
    fun compositionOrderIsSortedByIdRegardlessOfRolesOrSlots() {
        val models = listOf(
            WorkspaceWindowModel("z", primary = true, slot = WORKSPACE_PRIMARY_SLOT),
            WorkspaceWindowModel("a", primary = false, slot = 0),
            WorkspaceWindowModel("m", primary = false, slot = 2),
        )
        assertEquals(listOf("a", "m", "z"), workspaceCompositionOrder(models).map { it.profileId })
        // 交换主窗/存进空槽后角色变了，但组合顺序完全不变（按 id）。
        val swapped = listOf(
            WorkspaceWindowModel("z", primary = false, slot = 1),
            WorkspaceWindowModel("a", primary = true, slot = WORKSPACE_PRIMARY_SLOT),
            WorkspaceWindowModel("m", primary = false, slot = 2),
        )
        assertEquals(listOf("a", "m", "z"), workspaceCompositionOrder(swapped).map { it.profileId })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceHomeMainManagerTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val profiles = listOf(
        profile("a", "甲"),
        profile("b", "乙"),
        profile("c", "丙"),
        profile("d", "丁"),
        profile("e", "戊"),
        profile("vpn", "隧道", ConnectionMode.tailscale),
    )

    private fun manager(store: MemoryWorkspaceStore = MemoryWorkspaceStore()): WorkspaceManager =
        WorkspaceManager(app, store).also { it.reconcile(profiles) }

    private fun WorkspaceArray.slotPairs() = secondaries.sortedBy { it.slot }.map { it.slot to it.profileId }

    @Test
    fun emptySlotTapStoresLivePrimaryInExactSlot_andKeepsSplitVisibleWithHomeMain() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(manager.movePrimaryToSlot(2))
        assertTrue(manager.splitActive)
        assertTrue(manager.splitVisible)
        assertTrue(manager.mainIsHome)
        assertNull(manager.primaryId)
        assertEquals(2, manager.array.secondary("a")?.slot)
        assertEquals(0, manager.array.secondary("b")?.slot)
        assertEquals(2, manager.windowCount)
        // 主窗已是主页：再点空槽不移动任何窗口（UI 此时才弹选择器）。
        assertFalse(manager.movePrimaryToSlot(1))

        // 点已占用槽（主窗是主页）→ 该槽提升为主窗，槽位变空，仍保持分屏可见。
        manager.swapPrimary("a")
        assertEquals("a", manager.primaryId)
        assertFalse(manager.mainIsHome)
        assertNull(manager.array.secondary("a"))
        assertTrue(manager.splitVisible)
        assertEquals(listOf("b"), manager.array.secondaries.map { it.profileId })
    }

    @Test
    fun topListOpeningUnopenedRetainsPreviousPrimaryInFreeSlot_andPromotedNeedsNoNewWindow() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(manager.openInMain("c", ConnectionMode.direct))
        assertEquals("c", manager.primaryId)
        assertEquals(listOf(0 to "b", 1 to "a"), manager.array.slotPairs())
        assertNull(manager.message)
        assertTrue(manager.splitVisible)
        // 点已打开的行 = 提升主窗（与主窗交换），窗口集合不变。
        manager.swapPrimary("a")
        assertEquals("a", manager.primaryId)
        assertEquals(setOf("a", "b", "c"), manager.array.orderedIds.toSet())
        assertEquals(3, manager.windowCount)
        assertEquals(listOf(0 to "b", 1 to "c"), manager.array.slotPairs())
    }

    @Test
    fun openingNewConnectionOnFullArrayReplacesOldestSideWindow_withPrompt() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        manager.addToSplit("d", ConnectionMode.direct)
        assertTrue(manager.openInMain("e", ConnectionMode.direct))
        assertEquals("e", manager.primaryId)
        assertEquals(listOf(0 to "a", 1 to "c", 2 to "d"), manager.array.slotPairs())
        assertNotNull(manager.message)
        assertTrue(manager.message!!.contains("乙"))
    }

    @Test
    fun vpnConnectionsCanNeverJoinFromAnyEntry_andLeaveArrayUntouched() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        val before = manager.array
        assertFalse(manager.openInMain("vpn", ConnectionMode.tailscale))
        assertEquals(before, manager.array)
        assertEquals(AppStrings.get(R.string.workspace_split_direct_only), manager.message)
        manager.consumeMessage()
        assertFalse(manager.openInMain("vpn", ConnectionMode.systemVpn))
        assertEquals(before, manager.array)
        manager.consumeMessage()
        // 主窗是主页时也不能通过“打开进主窗/添加到分屏”进 VPN 连接。
        assertTrue(manager.movePrimaryToSlot(2))
        val home = manager.array
        assertFalse(manager.openInMain("vpn", ConnectionMode.tailscale))
        assertEquals(home, manager.array)
        manager.consumeMessage()
        assertFalse(manager.addToSplit("vpn", ConnectionMode.tailscale, preferSlot = 1))
        assertEquals(home, manager.array)
    }

    @Test
    fun seedingSidesWhileHomeMainFillsRequestedSlot_andKeepsHome() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(manager.movePrimaryToSlot(2))
        assertTrue(manager.addToSplit("c", ConnectionMode.direct, preferSlot = 1))
        assertTrue(manager.mainIsHome)
        assertNull(manager.primaryId)
        assertEquals(listOf(0 to "b", 1 to "c", 2 to "a"), manager.array.slotPairs())
        assertTrue(manager.splitVisible)
    }

    @Test
    fun homeInMainSurvivesPersistence_andColdStartRestoresIt() {
        val store = MemoryWorkspaceStore()
        val first = manager(store)
        first.enterSplit("a", ConnectionMode.direct)
        first.addToSplit("b", ConnectionMode.direct)
        assertTrue(first.movePrimaryToSlot(2))
        assertTrue(store.persisted.active)
        assertNull(store.persisted.array.primary)

        val restored = manager(store)
        assertTrue(restored.splitActive)
        assertTrue(restored.splitVisible)
        assertTrue(restored.mainIsHome)
        assertNull(restored.primaryId)
        assertEquals(listOf(0 to "b", 2 to "a"), restored.array.slotPairs())
    }

    @Test
    fun reconcileKeepsHomeInMainWhileWindowsRemain_andExitsWhenAllGone() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        assertTrue(manager.movePrimaryToSlot(2))
        manager.reconcile(profiles.filterNot { it.id == "b" })
        assertTrue(manager.mainIsHome)
        assertNull(manager.primaryId)
        assertEquals(listOf(1 to "c", 2 to "a"), manager.array.slotPairs())
        manager.reconcile(profiles.filter { it.id == "a" })
        assertTrue(manager.splitActive)
        assertTrue(manager.mainIsHome)
        assertEquals(listOf("a"), manager.array.orderedIds)
        manager.reconcile(emptyList())
        assertFalse(manager.splitActive)
        assertFalse(manager.splitVisible)
    }

    @Test
    fun credentialChangesOnlyInvalidateTheEditedWindow() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.invalidateCredentials("b")
        assertEquals(1, manager.credentialVersion("b"))
        assertEquals(0, manager.credentialVersion("a"))
        assertEquals(listOf("a", "b"), manager.array.orderedIds)
        manager.closeWorkspaceToConnections()
        manager.invalidateCredentials("b")
        assertEquals(listOf("a"), manager.array.orderedIds)
        assertNull(manager.fullscreenId)
    }

    @Test
    fun addressChangeInvalidatesOpenWindow_butInitialReconcileAndRenameDoNot() {
        val manager = manager()
        val initial = listOf(profile("a", "A"), profile("b", "B"))
        // 初始同步建立基线，不得把已恢复/新开的窗口误判为改址。
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.reconcile(initial)
        assertEquals(0, manager.credentialVersion("a"))
        assertEquals(0, manager.credentialVersion("b"))

        // 只改名字/收藏：URL 未变，不重建任何实例。
        manager.reconcile(listOf(initial[0], initial[1].copy(name = "B renamed", favorite = true)))
        assertEquals(0, manager.credentialVersion("a"))
        assertEquals(0, manager.credentialVersion("b"))

        // 分屏可见时 b 改址：只失效 b，保留阵列角色并等待组合按新 key 重建。
        val movedB = initial[1].copy(baseUrl = "https://b.example.test/another-path/")
        manager.reconcile(listOf(initial[0], movedB))
        assertEquals(0, manager.credentialVersion("a"))
        assertEquals(1, manager.credentialVersion("b"))
        assertEquals(listOf("a", "b"), manager.array.orderedIds)
        assertTrue(manager.splitVisible)

        // 回到列表（分屏离屏）时 a 改址：hidden 旧页直接丢弃，b 晋升为主窗。
        manager.closeWorkspaceToConnections()
        val movedA = initial[0].copy(baseUrl = "https://a.example.test/v2/")
        manager.reconcile(listOf(movedA, movedB))
        assertEquals(1, manager.credentialVersion("a"))
        assertEquals(listOf("b"), manager.array.orderedIds)
        assertEquals("b", manager.primaryId)
    }

    @Test
    fun addressChangeInvalidatesNonSplitFullscreenWindow() {
        val manager = manager()
        val initial = profile("a", "A")
        manager.openFullScreen("a", ConnectionMode.direct)
        manager.reconcile(listOf(initial))
        assertEquals(0, manager.credentialVersion("a"))
        manager.reconcile(listOf(initial.copy(baseUrl = "https://a.example.test/v2/")))
        assertEquals(1, manager.credentialVersion("a"))
        assertEquals("a", manager.fullscreenId)
    }

    @Test
    fun droppingWindowAfterLoginStateClearedRemovesHiddenOldPage() {
        val store = MemoryWorkspaceStore()
        val manager = manager(store)
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        manager.addToSplit("c", ConnectionMode.direct)
        // 回到连接主页：分屏隐藏但窗口仍存活。
        manager.closeWorkspaceToConnections()
        assertFalse(manager.splitVisible)
        assertTrue(manager.splitActive)
        // 清理 b 的登录态后丢弃其隐藏窗口，避免回来时复活旧页面。
        manager.dropWindow("b")
        assertEquals(listOf("a", "c"), manager.array.orderedIds)
        assertTrue(manager.splitActive)
        // 丢弃主窗 a：最旧小窗 c 顶上；再丢 c 后阵列清空并退出分屏。
        manager.dropWindow("a")
        assertEquals("c", manager.primaryId)
        manager.dropWindow("c")
        assertFalse(manager.splitActive)
        assertEquals(0, manager.array.windowCount)
        assertFalse(store.persisted.active)
        // 不在阵列里的 id 是 no-op。
        manager.dropWindow("b")
    }

    @Test
    fun exitSplitFromHomeMain_leavesNoFullscreenWindow_andCanReturnToSplit() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(manager.movePrimaryToSlot(2))
        manager.exitSplit()
        assertFalse(manager.splitVisible)
        assertNull(manager.fullscreenId)
        assertTrue(manager.splitActive)
        assertEquals(listOf("b", "a"), manager.array.orderedIds)
        assertTrue(manager.showSplitFromList())
        assertTrue(manager.splitVisible)
        assertTrue(manager.mainIsHome)
    }

    @Test
    fun openingFullscreenFromListWhileHomeMainRunning_joinsAsPrimaryWithoutLosingWindows() {
        val manager = manager()
        manager.enterSplit("a", ConnectionMode.direct)
        manager.addToSplit("b", ConnectionMode.direct)
        assertTrue(manager.movePrimaryToSlot(2))
        manager.closeWorkspaceToConnections()
        manager.openFullScreen("c", ConnectionMode.direct)
        assertEquals("c", manager.primaryId)
        assertFalse(manager.splitVisible)
        assertEquals("c", manager.fullscreenId)
        assertEquals(listOf(0 to "b", 2 to "a"), manager.array.slotPairs())
    }
}
