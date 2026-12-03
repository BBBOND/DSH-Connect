package com.bbbond.dshapp.token

import java.util.concurrent.ConcurrentHashMap

/**
 * 一次性启动令牌的进程内暂存区。
 *
 * 安全契约：
 * - 只在内存中存活，绝不写入 Profile、DataStore、日志或 saved state；
 * - 与 Profile 的精确 Origin 绑定：`take(id, baseUrl)` 在 origin 不匹配时直接丢弃并返回 null，
 *   防止编辑/删除后把旧令牌回放到新地址；
 * - 一次性：`take` 成功即移除；编辑、重新绑定、删除配置时由仓库主动 `clear(id)`；
 * - 超过 [MAX_AGE_MS] 未使用自动失效（DSH 启动令牌本身是进程级短凭据）。
 */
object TransientEntries {
    /** 未经使用的最长保留时间；仅用于防御异常流程长期挂起。 */
    const val MAX_AGE_MS: Long = 10 * 60 * 1000L

    private data class Entry(val url: String, val origin: String, val createdAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** 暂存一次启动入口；URL 必须是可解析的 http(s)。返回是否接受。 */
    fun put(profileId: String, entryUrl: String): Boolean {
        val origin = NavigationPolicy.origin(entryUrl) ?: return false
        entries[profileId] = Entry(entryUrl, origin, System.currentTimeMillis())
        return true
    }

    /** 读取但不消费；已失效或是另一 origin 的条目会被清除。 */
    fun peek(profileId: String): String? {
        val entry = entries[profileId] ?: return null
        if (isExpired(entry)) {
            entries.remove(profileId, entry)
            return null
        }
        return entry.url
    }

    /** 一次性取出；取到即清除。 */
    fun take(profileId: String): String? {
        val entry = entries.remove(profileId) ?: return null
        return entry.url.takeUnless { isExpired(entry) }
    }

    /**
     * 按 Origin 绑定取出。baseUrl 的 origin 与暂存入口不一致（例如用户编辑了地址）时，
     * 条目被丢弃且返回 null，绝不把旧令牌拼到新 Origin。
     */
    fun take(profileId: String, baseUrl: String): String? {
        val entry = entries[profileId] ?: return null
        val expectedOrigin = NavigationPolicy.origin(baseUrl)
        if (expectedOrigin == null || entry.origin != expectedOrigin || isExpired(entry)) {
            entries.remove(profileId, entry)
            return null
        }
        entries.remove(profileId, entry)
        return entry.url
    }

    fun clear(profileId: String) {
        entries.remove(profileId)
    }

    fun clear() = entries.clear()

    internal fun size(): Int = entries.size

    private fun isExpired(entry: Entry): Boolean =
        System.currentTimeMillis() - entry.createdAt > MAX_AGE_MS
}
