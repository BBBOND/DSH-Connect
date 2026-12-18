package com.bbbond.dshapp.token

import com.bbbond.dshapp.model.ConnectionProfile
import java.net.URI

/** Validated scan input. Not a data class: its token must not appear in toString. */
internal class ScannedConnection private constructor(
    val baseUrl: String,
    val token: String,
) {
    companion object {
        fun defaultName(id: String) = "DSH " + id.take(6).uppercase()

        fun parse(raw: String): ScannedConnection? {
            if (raw.length > 16_384) return null
            val parsed = TokenUrl.parse(raw) ?: return null
            val token = parsed.token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (UrlNormalizer.host(parsed.baseUrl) == null) return null
            if (TokenUrl.containsTokenInPathOrQuery(parsed.baseUrl, token)) return null
            return ScannedConnection(parsed.baseUrl, token)
        }
    }
}

/** Earlier scans used the host as the name. Never change the stored name or editor draft. */
internal fun ConnectionProfile.displayName(hideAddress: Boolean): String {
    if (!hideAddress) return name
    val uri = runCatching { URI(baseUrl) }.getOrNull() ?: return name
    val host = uri.host ?: return name
    val title = name.trim()
    return if (title.equals(host, true) || title.equals(host.removeSurrounding("[", "]"), true) ||
        title.equals(uri.rawAuthority, true) || title.equals(baseUrl, true)
    ) ScannedConnection.defaultName(id) else name
}
