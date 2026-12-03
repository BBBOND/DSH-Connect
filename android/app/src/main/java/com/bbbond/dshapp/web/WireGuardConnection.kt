package com.bbbond.dshapp.web

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.bbbond.dshapp.crypto.VaultCrypto
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 应用管理的 WireGuard 配置，仅为当前应用建立系统隧道。 */
internal class WireGuardConnection private constructor(private val context: Context) {
    private val configFile = AtomicFile(File(context.noBackupFilesDir, "wireguard.conf.enc"))
    private val operations = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backend by lazy { GoBackend(context) }
    private var owner: Any? = null
    @Volatile private var up = false
    private val tunnel = object : Tunnel {
        override fun getName() = "dsh-vpn"
        override fun onStateChange(newState: Tunnel.State) {
            up = newState == Tunnel.State.UP
        }
    }

    val hasConfig: Boolean get() = configFile.baseFile.exists()
    val isUp: Boolean get() = up

    suspend fun importConfig(uri: Uri) = withContext(Dispatchers.IO) {
        operations.withLock {
            val bytes = ByteArray(MAX_CONFIG_SIZE + 1)
            try {
                val size = requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    var read = 0
                    while (read < bytes.size) {
                        val next = input.read(bytes, read, bytes.size - read)
                        if (next == -1) break
                        read += next
                    }
                    read
                }
                require(size in 1..MAX_CONFIG_SIZE)
                val plain = bytes.copyOf(size)
                try {
                    // 在替换原配置前验证解析和本应用路由设置。
                    forThisApp(Config.parse(ByteArrayInputStream(plain)))
                    val encrypted = VaultCrypto.encrypt(plain)
                    val output = configFile.startWrite()
                    try {
                        output.write(encrypted)
                        configFile.finishWrite(output)
                    } catch (error: Exception) {
                        configFile.failWrite(output)
                        throw error
                    }
                } finally {
                    plain.fill(0)
                }
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun start(owner: Any) = withContext(Dispatchers.IO) {
        operations.withLock {
            val plain = VaultCrypto.decrypt(configFile.readFully())
            try {
                val config = forThisApp(Config.parse(ByteArrayInputStream(plain)))
                this@WireGuardConnection.owner = owner
                check(backend.setState(tunnel, Tunnel.State.UP, config) == Tunnel.State.UP)
            } finally {
                plain.fill(0)
            }
        }
    }

    /** 立即请求断开；用于 Compose onDispose 等不能挂起的路径。 */
    fun stop(owner: Any) {
        cleanupScope.launch { stopAndWait(owner) }
    }

    /** 等待隧道真正断开；用于在协程失败路径中确定性释放，避免清理与下一次启动重叠。 */
    suspend fun stopAndWait(owner: Any): Boolean = withContext(Dispatchers.IO) {
        operations.withLock {
            if (this@WireGuardConnection.owner !== owner) return@withContext false
            val stopped = runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }.isSuccess
            this@WireGuardConnection.owner = null
            stopped
        }
    }

    private fun forThisApp(config: Config): Config {
        val source = config.getInterface()
        require(source.addresses.isNotEmpty() && config.peers.isNotEmpty())
        val scoped = Interface.Builder()
            .setKeyPair(source.keyPair)
            .addAddresses(source.addresses)
            .addDnsServers(source.dnsServers)
            .addDnsSearchDomains(source.dnsSearchDomains)
            .includeApplication(context.packageName)
        source.listenPort.ifPresent { scoped.setListenPort(it) }
        source.mtu.ifPresent { scoped.setMtu(it) }
        return Config.Builder().setInterface(scoped.build()).addPeers(config.peers).build()
    }

    companion object {
        private const val MAX_CONFIG_SIZE = 64 * 1024
        private var instance: WireGuardConnection? = null

        @Synchronized
        fun get(context: Context): WireGuardConnection = instance
            ?: WireGuardConnection(context.applicationContext).also { instance = it }
    }
}
