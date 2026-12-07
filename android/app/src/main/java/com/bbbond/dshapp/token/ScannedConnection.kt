package com.bbbond.dshapp.token

import java.util.Locale

/** Validated scan input. Not a data class: its token must not appear in toString. */
internal class ScannedConnection private constructor(
    val baseUrl: String,
    val name: String,
    val token: String,
) {
    companion object {
        fun parse(raw: String): ScannedConnection? {
            if (raw.length > 16_384) return null
            val parsed = TokenUrl.parse(raw) ?: return null
            val token = parsed.token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val host = UrlNormalizer.host(parsed.baseUrl) ?: return null
            if (TokenUrl.containsTokenInPathOrQuery(parsed.baseUrl, token)) return null
            return ScannedConnection(parsed.baseUrl, host.lowercase(Locale.ROOT), token)
        }
    }
}
