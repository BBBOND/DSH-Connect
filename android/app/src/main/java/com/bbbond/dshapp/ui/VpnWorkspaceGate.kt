package com.bbbond.dshapp.ui

import android.app.Activity
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bbbond.dshapp.R
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.web.TailscaleClient
import com.bbbond.dshapp.web.WireGuardConnection
import com.bbbond.dshapp.web.activeVpn
import com.bbbond.dshapp.web.awaitVpnRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VpnWorkspaceGate(
    profile: ConnectionProfile,
    onEdit: () -> Unit,
    onExit: () -> Unit,
    workspace: @Composable (Network) -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    val wireGuard = remember(context) { WireGuardConnection.get(context) }
    val owner = remember { Any() }
    val scope = rememberCoroutineScope()
    val isTailscale = profile.connectionMode == ConnectionMode.tailscale
    var ready by remember { mutableStateOf<Network?>(null) }
    var vpnActive by remember { mutableStateOf(manager.activeVpn() != null) }
    var hasWireGuardConfig by remember { mutableStateOf(wireGuard.hasConfig) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmSwitch by remember { mutableStateOf(false) }
    var previousVpn by remember { mutableStateOf<Network?>(null) }

    DisposableEffect(manager) {
        val handler = Handler(Looper.getMainLooper())
        val refresh = Runnable {
            val active = manager.activeVpn()
            vpnActive = active != null
            if (ready != null && ready != active) {
                ready = null
                message = "VPN 路径已断开，请重新连接。"
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { handler.post(refresh) }
            override fun onLost(network: Network) { handler.post(refresh) }
            override fun onCapabilitiesChanged(network: Network, capabilities: android.net.NetworkCapabilities) {
                handler.post(refresh)
            }
        }
        manager.registerDefaultNetworkCallback(callback, handler)
        onDispose {
            manager.unregisterNetworkCallback(callback)
            handler.removeCallbacks(refresh)
            wireGuard.stop(owner)
        }
    }

    fun verifyRoute(startWireGuard: Boolean = false, excludeVpn: Network? = null) {
        busy = true
        message = "正在检查 VPN 和 DSH Web 是否可达"
        scope.launch {
            try {
                if (startWireGuard) wireGuard.start(owner)
                val network = awaitVpnRoute(manager, profile.baseUrl, excludeVpn)
                if (network == null || startWireGuard && !wireGuard.isUp) {
                    message = "设备尚未通过 VPN 访问到 DSH Web。请检查连接状态、DNS、目标路由和证书。"
                    if (startWireGuard) wireGuard.stopAndWait(owner)
                } else {
                    ready = network
                }
            } catch (error: CancellationException) {
                if (startWireGuard) withContext(NonCancellable) { wireGuard.stopAndWait(owner) }
                throw error
            } catch (_: Exception) {
                message = "VPN 连接失败，请检查 WireGuard 配置和系统授权。"
                if (startWireGuard) wireGuard.stopAndWait(owner)
            } finally {
                busy = false
            }
        }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            verifyRoute(startWireGuard = true, excludeVpn = previousVpn)
        }
        else {
            busy = false
            message = "未获得 Android 的 VPN 授权。"
        }
    }
    val importConfig = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    wireGuard.importConfig(uri)
                    hasWireGuardConfig = true
                    message = "WireGuard 配置已加密保存，可以连接。"
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    message = "无法导入。请选用包含地址和 Peer 的 WireGuard .conf 文件。"
                } finally {
                    busy = false
                }
            }
        }
    }

    fun connect() {
        previousVpn = manager.activeVpn()
        if (isTailscale) {
            if (TailscaleClient.connect(context)) verifyRoute(excludeVpn = previousVpn)
            else message = "请安装官方 Tailscale App 并登录 Tailnet。"
        } else {
            try {
                val intent = VpnService.prepare(context)
                if (intent == null) verifyRoute(startWireGuard = true, excludeVpn = previousVpn)
                else {
                    busy = true
                    consent.launch(intent)
                }
            } catch (_: Exception) {
                busy = false
                message = "无法请求 VPN 授权，请检查系统 VPN 设置。"
            }
        }
    }

    val network = ready
    if (network != null) {
        workspace(network)
        return
    }

    BackHandler(onBack = onExit)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
            .padding(24.dp).testTag("vpn_gate"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val label = if (isTailscale) "Tailscale" else "WireGuard"
        val appName = stringResource(R.string.app_name)
        Text("通过 $label 连接", style = MaterialTheme.typography.headlineSmall)
        Text(
            if (isTailscale) "$appName 使用官方 Tailscale App 的账号和隧道。首次使用请在 Tailscale 完成登录与系统授权。"
            else "导入服务端提供的 WireGuard 配置。$appName 建立的隧道只用于本应用，退出工作台时会断开。",
            style = MaterialTheme.typography.bodyMedium,
        )
        message?.let { Text(it, modifier = Modifier.testTag("vpn_status")) }
        if (busy) LinearProgressIndicator()
        if (isTailscale || hasWireGuardConfig) {
            Button(
                enabled = !busy,
                onClick = { if (manager.activeVpn() == null) connect() else confirmSwitch = true },
                modifier = Modifier.testTag("vpn_connect"),
            ) { Text("连接 $label") }
        }
        if (!isTailscale) {
            OutlinedButton(enabled = !busy, onClick = { importConfig.launch(arrayOf("*/*")) }) {
                Text(if (hasWireGuardConfig) "更换 WireGuard 配置" else "导入 WireGuard .conf")
            }
        }
        if (vpnActive) TextButton(enabled = !busy, onClick = { verifyRoute() }) { Text("验证当前 VPN 并打开") }
        TextButton(enabled = !busy, onClick = {
            if (isTailscale) {
                if (!TailscaleClient.open(context)) message = "尚未安装官方 Tailscale App。"
            } else {
                runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                    .onFailure { message = "无法打开系统 VPN 设置。" }
            }
        }) { Text(if (isTailscale) "打开 Tailscale App" else "系统 VPN 设置") }
        TextButton(enabled = !busy, onClick = onEdit) { Text("编辑连接") }
        TextButton(onClick = onExit) { Text("返回连接列表") }
    }

    if (confirmSwitch) {
        AlertDialog(
            onDismissRequest = { confirmSwitch = false },
            title = { Text("连接另一个 VPN？") },
            text = { Text("Android 同时只允许一条系统 VPN。继续可能断开设备当前的 VPN。") },
            confirmButton = { TextButton(onClick = { confirmSwitch = false; connect() }) { Text("继续连接") } },
            dismissButton = { TextButton(onClick = { confirmSwitch = false }) { Text("取消") } },
        )
    }
}
