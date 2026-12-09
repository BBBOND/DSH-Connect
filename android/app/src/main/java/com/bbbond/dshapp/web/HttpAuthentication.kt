package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

/** 不收集或提交 HTTP 密码；仅区分密码挑战与 DSH 的 Token 会话恢复。 */
object HttpAuthentication {
    val UNSUPPORTED_MESSAGE: String get() = AppStrings.get(R.string.http_authentication_this_server_requires_http_authentication_which_the)

    fun hasUnsupportedChallenge(headers: List<String>): Boolean = headers.any { header ->
        // WWW-Authenticate 可合并多个挑战；realm 等引号值里的逗号不能作为分隔符。
        var quoted = false
        var escaped = false
        val unquoted = buildString {
            header.forEach { char ->
                when {
                    escaped -> escaped = false
                    quoted && char == '\\' -> escaped = true
                    char == '"' -> { quoted = !quoted; append(' ') }
                    !quoted -> append(char)
                }
            }
        }
        unquoted.split(',').any { part ->
            val challenge = part.trim()
            val scheme = challenge.takeWhile { !it.isWhitespace() && it != '=' }
            val rest = challenge.drop(scheme.length).trimStart()
            // 带等号的是前一个挑战的参数。仅 Bearer 保留既有 DSH Token 恢复流程。
            scheme.isNotEmpty() && !rest.startsWith('=') && !scheme.equals("Bearer", ignoreCase = true)
        }
    }
}
