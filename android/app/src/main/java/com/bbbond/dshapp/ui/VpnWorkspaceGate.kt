package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R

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
    val resources = LocalResources.current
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
                message = resources.getString(R.string.vpn_workspace_gate_the_vpn_route_disconnected_please_reconnect)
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
        message = resources.getString(R.string.vpn_workspace_gate_checking_vpn_and_dsh_web_connectivity)
        scope.launch {
            try {
                if (startWireGuard) wireGuard.start(owner)
                val network = awaitVpnRoute(manager, profile.baseUrl, excludeVpn)
                if (network == null || startWireGuard && !wireGuard.isUp) {
                    message = resources.getString(R.string.vpn_workspace_gate_dsh_web_is_not_reachable_through_the)
                    if (startWireGuard) wireGuard.stopAndWait(owner)
                } else {
                    ready = network
                }
            } catch (error: CancellationException) {
                if (startWireGuard) withContext(NonCancellable) { wireGuard.stopAndWait(owner) }
                throw error
            } catch (_: Exception) {
                message = resources.getString(R.string.vpn_workspace_gate_could_not_connect_to_the_vpn_check)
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
            message = resources.getString(R.string.vpn_workspace_gate_android_vpn_permission_was_not_granted)
        }
    }
    val importConfig = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    wireGuard.importConfig(uri)
                    hasWireGuardConfig = true
                    message = resources.getString(R.string.vpn_workspace_gate_the_wireguard_configuration_was_saved_with_encryption)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    message = resources.getString(R.string.vpn_workspace_gate_could_not_import_choose_a_wireguard_conf)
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
            else message = resources.getString(R.string.vpn_workspace_gate_install_the_official_tailscale_app_and_sign)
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
                message = resources.getString(R.string.vpn_workspace_gate_could_not_request_vpn_permission_check_the)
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
        Text(resources.getString(R.string.vpn_workspace_gate_connect_via_s, label), style = MaterialTheme.typography.headlineSmall)
        Text(
            if (isTailscale) resources.getString(R.string.vpn_workspace_gate_s_uses_the_account_and_tunnel_from, appName)
            else resources.getString(R.string.vpn_workspace_gate_import_a_wireguard_configuration_from_your_server, appName),
            style = MaterialTheme.typography.bodyMedium,
        )
        message?.let { Text(it, modifier = Modifier.testTag("vpn_status")) }
        if (busy) LinearProgressIndicator()
        if (isTailscale || hasWireGuardConfig) {
            Button(
                enabled = !busy,
                onClick = { if (manager.activeVpn() == null) connect() else confirmSwitch = true },
                modifier = Modifier.testTag("vpn_connect"),
            ) { Text(resources.getString(R.string.vpn_workspace_gate_connect_s, label)) }
        }
        if (!isTailscale) {
            OutlinedButton(enabled = !busy, onClick = { importConfig.launch(arrayOf("*/*")) }) {
                Text(if (hasWireGuardConfig) resources.getString(R.string.vpn_workspace_gate_replace_wireguard_configuration) else resources.getString(R.string.vpn_workspace_gate_import_wireguard_conf))
            }
        }
        if (vpnActive) TextButton(enabled = !busy, onClick = { verifyRoute() }) { Text(resources.getString(R.string.vpn_workspace_gate_verify_current_vpn_and_open)) }
        TextButton(enabled = !busy, onClick = {
            if (isTailscale) {
                if (!TailscaleClient.open(context)) message = resources.getString(R.string.vpn_workspace_gate_the_official_tailscale_app_is_not_installed)
            } else {
                runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                    .onFailure { message = resources.getString(R.string.vpn_workspace_gate_could_not_open_system_vpn_settings) }
            }
        }) { Text(if (isTailscale) resources.getString(R.string.vpn_workspace_gate_open_tailscale_app) else resources.getString(R.string.vpn_workspace_gate_system_vpn_settings)) }
        TextButton(enabled = !busy, onClick = onEdit) { Text(resources.getString(R.string.bind_screen_edit_connection)) }
        TextButton(onClick = onExit) { Text(resources.getString(R.string.vpn_workspace_gate_back_to_connections)) }
    }

    if (confirmSwitch) {
        AlertDialog(
            onDismissRequest = { confirmSwitch = false },
            title = { Text(resources.getString(R.string.vpn_workspace_gate_connect_another_vpn)) },
            text = { Text(resources.getString(R.string.vpn_workspace_gate_android_allows_only_one_system_vpn_at)) },
            confirmButton = { TextButton(onClick = { confirmSwitch = false; connect() }) { Text(resources.getString(R.string.vpn_workspace_gate_continue_connecting)) } },
            dismissButton = { TextButton(onClick = { confirmSwitch = false }) { Text(resources.getString(R.string.bind_screen_cancel)) } },
        )
    }
}
