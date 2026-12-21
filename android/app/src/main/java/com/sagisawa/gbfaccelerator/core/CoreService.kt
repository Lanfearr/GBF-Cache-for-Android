package com.sagisawa.gbfaccelerator.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.sagisawa.gbfaccelerator.R
import com.sagisawa.gbfaccelerator.patch.BrowserCatalog
import com.sagisawa.gbfaccelerator.proxy.MihomoConfigBuilder
import com.sagisawa.gbfaccelerator.proxy.ProxyRuntime
import com.sagisawa.gbfaccelerator.proxy.ProxySettings
import com.sagisawa.gbfaccelerator.proxy.SubscriptionStore
import com.sagisawa.gbfaccelerator.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress

class CoreService : VpnService() {

    companion object {
        private const val TAG = "GBF-ACC-Service"
        const val CHANNEL_ID = "gbf_accelerator_core_channel"
        const val NOTIFICATION_ID = 8124

        const val ACTION_START = "com.sagisawa.gbfaccelerator.ACTION_START"
        const val ACTION_STOP = "com.sagisawa.gbfaccelerator.ACTION_STOP"
        const val ACTION_RELOAD_PROXY = "com.sagisawa.gbfaccelerator.ACTION_RELOAD_PROXY"

        private const val TUN_GATEWAY = "172.19.0.1"
        private const val TUN_SUBNET_PREFIX = 30
        private const val TUN_PORTAL = "172.19.0.2"
        private const val TUN_MTU = 9000

        fun start(context: Context) {
            val intent = Intent(context, CoreService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Foreground service start failed: ${e.message}")
                CoreManager.logSystem("[-] VPN 服务启动失败: ${e.message}")
                VpnController.update(VpnController.State.ERROR, e.message ?: "VPN service start failed")
            }
        }

        fun stop(context: Context) {
            CoreManager.logSystem("[*] Stop requested")
            CoreManager.stopCore()
            val intent = Intent(context, CoreService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: Throwable) {
                Log.w(TAG, "Explicit stop intent failed: ${e.message}")
                context.stopService(Intent(context, CoreService::class.java))
            }
        }

        fun reloadProxy(context: Context) {
            if (CoreManager.currentState != CoreManager.State.RUNNING) return
            val intent = Intent(context, CoreService::class.java).apply {
                action = ACTION_RELOAD_PROXY
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Throwable) {
                Log.w(TAG, "Foreground reload proxy intent failed: ${e.message}")
                try {
                    context.startService(intent)
                } catch (fallbackError: Throwable) {
                    Log.w(TAG, "Reload proxy intent failed: ${fallbackError.message}")
                    CoreManager.logSystem("[-] 重载上游代理失败: ${fallbackError.message}")
                }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var isForeground = false
    private var isTunStarting = false
    private var isTunStarted = false
    private var failoverJob: Job? = null
    private var notificationTickerJob: Job? = null
    private val reloadMutex = Mutex()

    @Volatile
    private var uploadSpeedText = "0 Bytes"

    @Volatile
    private var downloadSpeedText = "0 Bytes"

    private val stateListener: (CoreManager.State) -> Unit = { state ->
        updateNotification(state)
        when (state) {
            CoreManager.State.RUNNING -> startTun()
            CoreManager.State.STOPPED, CoreManager.State.CRASHED -> {
                if (!isTunStarting) {
                    stopTun()
                }
            }
            else -> Unit
        }
        if (state == CoreManager.State.STOPPED && isForeground && !isTunStarted) {
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "CoreService created")
        createNotificationChannel()
        CoreManager.addStateListener(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        Log.i(TAG, "onStartCommand action: $action")

        if (action == ACTION_STOP) {
            stopTun()
            CoreManager.stopCore()
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_RELOAD_PROXY) {
            startAsForeground(CoreManager.currentState)
            if (CoreManager.currentState == CoreManager.State.RUNNING) {
                reloadProxyConfig()
            }
            return START_STICKY
        }

        startAsForeground(CoreManager.currentState)

        if (CoreManager.currentState == CoreManager.State.STOPPED || CoreManager.currentState == CoreManager.State.CRASHED) {
            CoreManager.startCore(applicationContext)
        } else if (CoreManager.currentState == CoreManager.State.RUNNING) {
            startTun()
        }

        return START_STICKY
    }

    private fun startTun() {
        if (isTunStarted || isTunStarting) return
        isTunStarting = true
        VpnController.update(VpnController.State.STARTING)
        scope.launch {
            reloadMutex.withLock {
                startTunInternal()
            }
        }
    }

    private suspend fun startTunInternal() {
            try {
                val profileDir = File(filesDir, "mihomo")
                if (!profileDir.isDirectory && !profileDir.mkdirs()) {
                    throw IllegalStateException("Cannot create mihomo profile directory: ${profileDir.absolutePath}")
                }
                val configFile = File(profileDir, "config.yaml")
                val baseConfig = assets.open("gbf-cache.yaml").bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }
                val activeSubscription = SubscriptionStore.getActive(this@CoreService)
                val proxyActive = ProxySettings.isEnabled(this@CoreService) &&
                    activeSubscription != null &&
                    activeSubscription.nodes.isNotEmpty()
                val configText = MihomoConfigBuilder.build(
                    baseConfig = baseConfig,
                    nodes = activeSubscription?.nodes ?: emptyList(),
                    proxyActive = proxyActive,
                    routeAllTraffic = proxyActive && ProxySettings.isAllTrafficMode(this@CoreService)
                )
                configFile.writeText(configText, Charsets.UTF_8)

                CoreManager.logSystem("[*] Loading mihomo configuration from ${profileDir.absolutePath}...")
                Clash.reset()
                Clash.clearOverride(Clash.OverrideSlot.Session)
                withTimeout(15000) {
                    Clash.load(profileDir).await()
                }
                CoreManager.logSystem("[+] mihomo configuration loaded")

                ProxyRuntime.setListenAddress(null)
                if (proxyActive) {
                    val listenAddress = Clash.startHttp("127.0.0.1:${MihomoConfigBuilder.LOCAL_MIXED_PORT}")
                        ?: Clash.startHttp("127.0.0.1:0")
                        ?: throw IllegalStateException("无法启动本地订阅代理监听端口")
                    ProxyRuntime.setListenAddress(listenAddress)
                    CoreManager.logSystem("[+] subscription proxy listener: $listenAddress")
                }

                CoreManager.applyRuntimeConfigSync(ProxySettings.runtimeConfigPatch(this@CoreService))
                if (proxyActive) {
                    val manualNode = ProxySettings.getManualNode(this@CoreService)
                    if (!manualNode.isNullOrBlank()) {
                        val selected = runCatching {
                            Clash.patchSelector(MihomoConfigBuilder.GROUP_UPSTREAM, manualNode)
                        }.getOrDefault(false)
                        if (!selected) {
                            ProxySettings.clearManualNode(this@CoreService)
                        }
                    }
                }

                if (CoreManager.currentState != CoreManager.State.RUNNING) {
                    throw IllegalStateException("GBF core is not running")
                }

                val builder = Builder()
                    .setSession("GBF Cache")
                    .addAddress(TUN_GATEWAY, TUN_SUBNET_PREFIX)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(TUN_PORTAL)
                    .setMtu(TUN_MTU)
                    .setBlocking(false)

                val selectedPackages = BrowserCatalog.resolveSelectedPackages(this@CoreService)
                var allowedCount = 0
                for (pkg in selectedPackages) {
                    try {
                        builder.addAllowedApplication(pkg)
                        allowedCount++
                        CoreManager.logSystem("[+] VPN allowlist: $pkg")
                    } catch (_: Throwable) {
                        CoreManager.logSystem("[*] VPN allowlist skipped (not installed): $pkg")
                    }
                }

                if (allowedCount == 0) {
                    throw IllegalStateException("No selected browser is installed")
                }

                val fd = builder.establish()?.detachFd()
                    ?: throw IllegalStateException("VPN establishment rejected by system")

                CoreManager.logSystem("[*] Starting TUN stack=gvisor...")
                Clash.startTun(
                    fd = fd,
                    stack = "gvisor",
                    gateway = "$TUN_GATEWAY/$TUN_SUBNET_PREFIX",
                    portal = TUN_PORTAL,
                    dns = TUN_PORTAL,
                    markSocket = { socketFd -> protect(socketFd) },
                    querySocketUid = ::queryUid
                )
                CoreManager.logSystem("[+] Clash.startTun returned")

                isTunStarted = true
                isTunStarting = false
                VpnController.update(VpnController.State.RUNNING)
                CoreManager.logSystem("[+] VPN TUN started (selected browsers only)")
                startFailoverMonitor(proxyActive)
                updateNotification(CoreManager.currentState)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to start VPN", e)
                isTunStarting = false
                isTunStarted = false
                runCatching { Clash.stopTun() }
                runCatching { Clash.stopHttp() }
                ProxyRuntime.setListenAddress(null)
                val reason = e.message ?: e.javaClass.simpleName
                VpnController.update(VpnController.State.ERROR, reason)
                CoreManager.logSystem("[-] VPN 启动失败: $reason")
                CoreManager.stopCore()
                stopSelf()
            }
    }

    private fun queryUid(
        protocol: Int,
        source: InetSocketAddress,
        target: InetSocketAddress
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        return runCatching {
            connectivity?.getConnectionOwnerUid(protocol, source, target) ?: -1
        }.getOrDefault(-1)
    }

    private fun stopTun() {
        CoreManager.logSystem("[*] Stopping VPN TUN...")
        failoverJob?.cancel()
        failoverJob = null
        runCatching { Clash.stopTun() }
        runCatching { Clash.stopHttp() }
        ProxyRuntime.setListenAddress(null)
        runCatching { Clash.reset() }
        runCatching { Clash.clearOverride(Clash.OverrideSlot.Session) }
        isTunStarted = false
        isTunStarting = false
        if (VpnController.state != VpnController.State.ERROR) {
            VpnController.update(VpnController.State.STOPPED)
        }
        CoreManager.logSystem("[+] VPN TUN stopped")
    }

    private fun reloadProxyConfig() {
        scope.launch {
            reloadMutex.withLock {
                try {
                    CoreManager.logSystem("[*] Reloading upstream proxy configuration...")
                    stopTun()
                    if (CoreManager.currentState == CoreManager.State.RUNNING &&
                        !isTunStarted && !isTunStarting
                    ) {
                        isTunStarting = true
                        VpnController.update(VpnController.State.STARTING)
                        startTunInternal()
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed to reload proxy configuration", e)
                    CoreManager.logSystem("[-] 重载上游代理失败: ${e.message}")
                }
            }
        }
    }

    private fun startFailoverMonitor(enabled: Boolean) {
        failoverJob?.cancel()
        failoverJob = null
        if (!enabled) return
        failoverJob = scope.launch {
            while (isActive) {
                delay(15_000)
                val manual = ProxySettings.getManualNode(this@CoreService) ?: continue
                try {
                    Clash.healthCheck(MihomoConfigBuilder.GROUP_UPSTREAM).await()
                    val group = Clash.queryGroup(
                        MihomoConfigBuilder.GROUP_UPSTREAM,
                        ProxySort.Default
                    )
                    if (group.now == manual) {
                        val proxy = group.proxies.firstOrNull { it.name == manual }
                        if (proxy != null && proxy.delay <= 0) {
                            val switched = Clash.patchSelector(
                                MihomoConfigBuilder.GROUP_UPSTREAM,
                                MihomoConfigBuilder.GROUP_AUTO
                            )
                            if (switched) {
                                ProxySettings.clearManualNode(this@CoreService)
                                CoreManager.logSystem("[*] 手动节点不可用，已切换回自动选择: $manual")
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun startAsForeground(state: CoreManager.State) {
        val notification = buildNotification(state)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        isForeground = true
        startNotificationTicker()
    }

    private fun startNotificationTicker() {
        if (notificationTickerJob?.isActive == true) return
        notificationTickerJob = scope.launch {
            while (isActive) {
                refreshNotificationSpeeds()
                updateNotification(CoreManager.currentState)
                delay(1_000)
            }
        }
    }

    private fun refreshNotificationSpeeds() {
        if (!isTunStarted) {
            uploadSpeedText = "0 Bytes"
            downloadSpeedText = "0 Bytes"
            return
        }
        val traffic = runCatching { Clash.queryTrafficNow() }.getOrNull()
        if (traffic == null) {
            uploadSpeedText = "0 Bytes"
            downloadSpeedText = "0 Bytes"
            return
        }
        uploadSpeedText = runCatching { traffic.trafficUpload() }.getOrDefault("0 Bytes")
        downloadSpeedText = runCatching { traffic.trafficDownload() }.getOrDefault("0 Bytes")
    }

    private fun updateNotification(state: CoreManager.State) {
        if (!isForeground) return
        val notification = buildNotification(state)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(state: CoreManager.State): Notification {
        val contentText = when (state) {
            CoreManager.State.RUNNING -> {
                if (isTunStarted) {
                    val metrics = CoreManager.currentMetrics
                    getString(
                        R.string.notification_metrics_format,
                        uploadSpeedText,
                        downloadSpeedText,
                        metrics.totalHits,
                        metrics.cacheMisses
                    )
                } else {
                    "Starting VPN | Proxy 127.0.0.1:8124 (PID ${CoreManager.currentMetrics.pid})"
                }
            }
            CoreManager.State.STARTING -> "Launching Go Core daemon..."
            CoreManager.State.STOPPING -> "Stopping Go Core..."
            CoreManager.State.STOPPED -> "Proxy is stopped"
            CoreManager.State.CRASHED -> "Proxy crashed or failed to start"
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("GBF Cache Service")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(state == CoreManager.State.RUNNING || state == CoreManager.State.STARTING)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GBF Cache Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the local Go Core proxy active in background"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    override fun onRevoke() {
        CoreManager.logSystem("[*] VPN permission revoked by system")
        stopTun()
        CoreManager.stopCore()
        stopSelf()
        super.onRevoke()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching { Clash.forceGc() }
    }

    override fun onDestroy() {
        Log.i(TAG, "CoreService destroying, stopping VPN and CoreManager...")
        CoreManager.removeStateListener(stateListener)
        stopTun()
        CoreManager.stopCore()
        scope.cancel()
        isForeground = false
        super.onDestroy()
    }
}
