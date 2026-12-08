package com.bbbond.dshapp.web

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
        FailureKind.DNS -> "无法解析此域名"
        FailureKind.TIMEOUT -> "连接超时"
        FailureKind.CONNECT -> "网络不可达"
        FailureKind.TLS -> "无法验证服务器身份。为保护会话凭据，已阻止连接"
        FailureKind.AUTH -> "连接可用，但登录状态已失效"
        FailureKind.HTTP_AUTH_UNSUPPORTED -> HttpAuthentication.UNSUPPORTED_MESSAGE
        FailureKind.FORBIDDEN -> "服务器拒绝此访问地址；请检查 DSH 可信 Host 和认证配置"
        FailureKind.NOT_FOUND -> "页面不存在；请检查反向代理的路径前缀和尾斜杠"
        FailureKind.REDIRECT_LOOP -> "重定向循环；请检查反向代理前缀与 Cookie Path"
        FailureKind.SERVER -> "服务器返回错误（${failure.httpStatus ?: "5xx"}）"
        FailureKind.CLEARTEXT_BLOCKED -> "系统安全策略禁止明文 HTTP"
        FailureKind.OFFLINE -> "网络已断开"
        FailureKind.RENDERER -> "网页渲染进程已退出"
        FailureKind.BLOCKED_SCOPE -> failure.detail ?: "已阻止跳出可信地址的自动跳转"
        FailureKind.OTHER, FailureKind.NONE -> "页面加载失败"
    }

    fun hint(failure: Failure, mode: ConnectionMode): String? = when (failure.kind) {
        FailureKind.DNS -> if (mode == ConnectionMode.tailscale) {
            "如果使用 Tailscale，请确认已连接且 MagicDNS / ACL 允许本应用访问此主机。"
        } else {
            "请确认域名拼写与当前网络的 DNS；不要为了绕过解析失败直接改成 IP。"
        }
        FailureKind.TIMEOUT, FailureKind.CONNECT -> when (mode) {
            ConnectionMode.tailscale -> "当前无法访问此 Tailnet 地址，请检查 Tailscale 已连接并允许本应用访问。"
            ConnectionMode.systemVpn -> "此地址需要特定网络，请先连接对应的 VPN。"
            else -> "请检查网络连接、端口与反向代理是否可达。"
        }
        FailureKind.TLS -> "不提供“忽略证书错误继续”。请为服务端配置有效证书，或在设备上信任相应 CA。"
        FailureKind.AUTH -> "客户端会尝试本机加密保存的启动令牌一次；仍失败请更新令牌或按网页提示重新认证。"
        FailureKind.HTTP_AUTH_UNSUPPORTED -> "请使用 DSH 的 Token/Cookie 登录入口；应用不会弹出 HTTP 用户名、密码框或提交此类凭据。"
        FailureKind.FORBIDDEN -> "若使用反向代理，请确认转发 Host 未被改写，并符合 DSH 的可信 Host 配置。"
        FailureKind.NOT_FOUND -> "确认入口地址包含正确的前缀与结尾斜杠，例如 https://host/ui/。"
        FailureKind.REDIRECT_LOOP -> "检查反向代理是否把 /ui 反复重写到自身，以及 Cookie Path 是否匹配。"
        FailureKind.CLEARTEXT_BLOCKED ->
            "设备或 WebView 拒绝了明文 HTTP。请确认已为此连接启用明文 HTTP；设备策略要求加密时请使用 HTTPS。"
        FailureKind.SERVER -> "服务端暂时不可用；可稍后手动重试。"
        FailureKind.OFFLINE -> "页面与已输入内容会保留；恢复网络后手动重试，客户端不会自动重载。"
        FailureKind.RENDERER -> "当前页面输入不保证恢复；可重新创建 WebView。"
        FailureKind.BLOCKED_SCOPE -> "外部站点或挂载路径外的地址不会在容器内加载。"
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
