package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import com.bbbond.dshapp.model.ConnectionMode

/** 主框架失败分类（设计 §5.3）。分类只描述“发生了什么”，文案在 FailureMessages。 */
enum class FailureKind {
    NONE,
    DNS,
    TIMEOUT,
    CONNECT,
    TLS,
    AUTH,
    HTTP_AUTH_UNSUPPORTED,
    FORBIDDEN,
    NOT_FOUND,
    REDIRECT_LOOP,
    SERVER,
    CLEARTEXT_BLOCKED,
    OFFLINE,
    RENDERER,
    BLOCKED_SCOPE,
    OTHER,
}

data class Failure(val kind: FailureKind, val httpStatus: Int? = null, val detail: String? = null)

object FailureClassifier {
    // WebViewClient.ERROR_* 的稳定数值（不引用 Android 常量以保持 JVM 可测）。
    private const val ERROR_HOST_LOOKUP = -2
    private const val ERROR_CONNECT = -6
    private const val ERROR_TIMEOUT = -8
    private const val ERROR_REDIRECT_LOOP = -9
    private const val ERROR_UNSUPPORTED_SCHEME = -10
    private const val ERROR_FAILED_SSL_HANDSHAKE = -11
    private const val ERROR_BAD_URL = -12
    private const val ERROR_FILE_NOT_FOUND = -14
    private const val ERROR_TOO_MANY_REQUESTS = -15
    private const val ERROR_UNSAFE_RESOURCE = -16

    fun fromWebViewError(errorCode: Int, description: String?): Failure {
        val text = description.orEmpty()
        // Chromium 的明文拦截以 net::ERR_CLEARTEXT_NOT_PERMITTED 出现，需要单独提示。
        if (text.contains("ERR_CLEARTEXT_NOT_PERMITTED", ignoreCase = true)) {
            return Failure(FailureKind.CLEARTEXT_BLOCKED, detail = "ERR_CLEARTEXT_NOT_PERMITTED")
        }
        val kind = when (errorCode) {
            ERROR_HOST_LOOKUP -> FailureKind.DNS
            ERROR_TIMEOUT -> FailureKind.TIMEOUT
            ERROR_CONNECT -> FailureKind.CONNECT
            ERROR_REDIRECT_LOOP -> FailureKind.REDIRECT_LOOP
            ERROR_FAILED_SSL_HANDSHAKE -> FailureKind.TLS
            ERROR_UNSUPPORTED_SCHEME, ERROR_BAD_URL -> FailureKind.OTHER
            ERROR_FILE_NOT_FOUND -> FailureKind.OTHER
            ERROR_TOO_MANY_REQUESTS -> FailureKind.SERVER
            ERROR_UNSAFE_RESOURCE -> FailureKind.OTHER
            else -> FailureKind.OTHER
        }
        return Failure(kind, detail = text.takeIf { it.isNotBlank() }?.take(120))
    }

    fun fromHttpStatus(status: Int): Failure? = when (status) {
        401, 407 -> Failure(FailureKind.AUTH, status)
        403 -> Failure(FailureKind.FORBIDDEN, status)
        404, 410 -> Failure(FailureKind.NOT_FOUND, status)
        in 500..599 -> Failure(FailureKind.SERVER, status)
        else -> null
    }
}

/** 面向用户的分类文案与可执行动作（设计 §9.2）。 */
object FailureMessages {
    fun title(failure: Failure, mode: ConnectionMode): String = when (failure.kind) {
        FailureKind.DNS -> AppStrings.get(R.string.failure_messages_cannot_resolve_this_domain)
        FailureKind.TIMEOUT -> AppStrings.get(R.string.failure_messages_connection_timed_out)
        FailureKind.CONNECT -> AppStrings.get(R.string.failure_messages_network_unreachable)
        FailureKind.TLS -> AppStrings.get(R.string.failure_messages_cannot_verify_the_server_s_identity_the)
        FailureKind.AUTH -> AppStrings.get(R.string.failure_messages_the_server_is_reachable_but_your_session)
        FailureKind.HTTP_AUTH_UNSUPPORTED -> HttpAuthentication.UNSUPPORTED_MESSAGE
        FailureKind.FORBIDDEN -> AppStrings.get(R.string.failure_messages_the_server_rejected_this_address_check_dsh)
        FailureKind.NOT_FOUND -> AppStrings.get(R.string.failure_messages_page_not_found_check_the_reverse_proxy)
        FailureKind.REDIRECT_LOOP -> AppStrings.get(R.string.failure_messages_redirect_loop_check_the_reverse_proxy_prefix)
        FailureKind.SERVER -> AppStrings.get(R.string.failure_messages_the_server_returned_an_error_s, failure.httpStatus ?: "5xx")
        FailureKind.CLEARTEXT_BLOCKED -> AppStrings.get(R.string.failure_messages_system_security_policy_blocks_plain_http)
        FailureKind.OFFLINE -> AppStrings.get(R.string.web_view_screen_network_disconnected)
        FailureKind.RENDERER -> AppStrings.get(R.string.web_view_screen_the_web_rendering_process_exited)
        FailureKind.BLOCKED_SCOPE -> failure.detail ?: AppStrings.get(R.string.failure_messages_blocked_an_automatic_redirect_outside_the_trusted)
        FailureKind.OTHER, FailureKind.NONE -> AppStrings.get(R.string.failure_messages_could_not_load_page)
    }

    fun hint(failure: Failure, mode: ConnectionMode): String? = when (failure.kind) {
        FailureKind.DNS -> if (mode == ConnectionMode.tailscale) {
            AppStrings.get(R.string.failure_messages_if_you_use_tailscale_check_that_it)
        } else {
            AppStrings.get(R.string.failure_messages_check_the_domain_spelling_and_your_network)
        }
        FailureKind.TIMEOUT, FailureKind.CONNECT -> when (mode) {
            ConnectionMode.tailscale -> AppStrings.get(R.string.failure_messages_this_tailnet_address_is_unreachable_check_that)
            ConnectionMode.systemVpn -> AppStrings.get(R.string.failure_messages_this_address_requires_a_specific_network_connect)
            else -> AppStrings.get(R.string.failure_messages_check_the_network_connection_port_and_reverse)
        }
        FailureKind.TLS -> AppStrings.get(R.string.failure_messages_certificate_errors_cannot_be_bypassed_configure_a)
        FailureKind.AUTH -> AppStrings.get(R.string.failure_messages_the_app_tries_the_encrypted_launch_token)
        FailureKind.HTTP_AUTH_UNSUPPORTED -> AppStrings.get(R.string.failure_messages_use_dsh_token_cookie_login_the_app)
        FailureKind.FORBIDDEN -> AppStrings.get(R.string.failure_messages_if_you_use_a_reverse_proxy_ensure)
        FailureKind.NOT_FOUND -> AppStrings.get(R.string.failure_messages_check_that_the_entry_address_includes_the)
        FailureKind.REDIRECT_LOOP -> AppStrings.get(R.string.failure_messages_check_whether_the_reverse_proxy_repeatedly_rewrites)
        FailureKind.CLEARTEXT_BLOCKED ->
            AppStrings.get(R.string.failure_messages_the_device_or_webview_rejected_plain_http)
        FailureKind.SERVER -> AppStrings.get(R.string.failure_messages_the_server_is_temporarily_unavailable_retry_manually)
        FailureKind.OFFLINE -> AppStrings.get(R.string.web_view_screen_the_page_and_your_input_are_kept)
        FailureKind.RENDERER -> AppStrings.get(R.string.failure_messages_current_page_input_may_not_be_restored)
        FailureKind.BLOCKED_SCOPE -> AppStrings.get(R.string.failure_messages_external_sites_and_addresses_outside_the_mount)
        FailureKind.OTHER, FailureKind.NONE -> null
    }

    fun offersVpnSettings(failure: Failure, mode: ConnectionMode): Boolean =
        mode != ConnectionMode.direct && when (failure.kind) {
            FailureKind.DNS, FailureKind.TIMEOUT, FailureKind.CONNECT, FailureKind.OFFLINE -> true
            else -> false
        }

    fun offersNetworkSettings(failure: Failure): Boolean = when (failure.kind) {
        FailureKind.DNS, FailureKind.TIMEOUT, FailureKind.CONNECT, FailureKind.OFFLINE -> true
        else -> false
    }
}
