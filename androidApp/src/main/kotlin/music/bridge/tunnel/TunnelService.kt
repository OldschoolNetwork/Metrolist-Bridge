package music.bridge.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.metrolist.android.MainActivity
import com.metrolist.android.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

class TunnelService : VpnService() {
    private var session: TunnelEngine.Request? = null
    private var commandId = 0

    // Access to the native controller and the descriptor is serialized across service restarts.
    private var core: CoreController? = null
    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        commandId = startId
        val next = TunnelEngine.request
        if (intent?.action == DISCONNECT || next == null) {
            disconnect()
        } else if (session !== next) {
            session = next
            try {
                showNotification(R.string.bridge_tunnel_starting)
                connect(next)
            } catch (_: RuntimeException) {
                disconnect(failed = true)
            }
        }
        return START_NOT_STICKY
    }

    private fun connect(next: TunnelEngine.Request) {
        worker.launch {
            if (TunnelEngine.request !== next) return@launch
            // The native core owns a duplicate descriptor. Keep the VPN interface
            // while swapping the core so other apps do not temporarily bypass it.
            release(keepTunnel = next.vpn)
            if (TunnelEngine.request !== next) return@launch
            val success =
                try {
                    TunnelEngine.initialize(applicationContext)
                    val config = TunnelConfig.service(next.outbound, next.vpn, TunnelEngine.proxyPassword)
                    val controller = Libv2ray.newCoreController(Callbacks)
                    core = controller
                    if (next.vpn && tun == null) tun = establishTunnel()
                    // This Xray version duplicates the TUN fd and only closes its duplicate.
                    controller.startLoop(config, tun?.fd ?: 0)
                    // Free the serial worker so stopLoop can cancel the native probe on disconnect.
                    withContext(Dispatchers.IO) { controller.measureDelay(TunnelConfig.PROBE_URL) >= 0 }
                } catch (_: Exception) {
                    false
                } catch (_: LinkageError) {
                    false
                }
            withContext(Dispatchers.Main.immediate) {
                if (session !== next || TunnelEngine.request !== next) return@withContext
                if (success) {
                    try {
                        showNotification(if (next.vpn) R.string.bridge_tunnel_vpn else R.string.bridge_tunnel_proxy)
                        TunnelEngine.connected(next)
                    } catch (_: RuntimeException) {
                        disconnect(failed = true)
                    }
                } else {
                    disconnect(failed = true)
                }
            }
        }
    }

    private fun establishTunnel(): ParcelFileDescriptor {
        check(prepare(this) == null)
        val builder =
            Builder()
                .setSession(getString(R.string.bridge_tunnel_title))
                .setConfigureIntent(openApp())
                .setMtu(TunnelConfig.MTU)
                .addAddress("10.87.0.1", 32)
                .addAddress("fd87:87::1", 128)
                .addDnsServer("1.1.1.1")
                .addDnsServer("1.0.0.1")
                // Xray sockets must leave directly. Metrolist uses the authenticated local listener.
                .addDisallowedApplication(packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        for (cidr in INTERNET_ROUTES) {
            builder.addRoute(cidr.substringBefore('/'), cidr.substringAfter('/').toInt())
        }
        return checkNotNull(builder.establish())
    }

    private fun release(keepTunnel: Boolean = false) {
        runCatching { core?.stopLoop() }
        core = null
        if (keepTunnel) return
        runCatching { tun?.close() }
        tun = null
    }

    private fun disconnect(failed: Boolean = false) {
        session?.let { TunnelEngine.finish(it, failed) }
        session = null
        worker.launch { release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(commandId)
    }

    override fun onRevoke() {
        Handler(Looper.getMainLooper()).post {
            if (session?.vpn == true && session === TunnelEngine.request) disconnect()
        }
    }

    override fun onDestroy() {
        session?.let { TunnelEngine.finish(it) }
        session = null
        worker.launch { release() }
        super.onDestroy()
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    @Suppress("DEPRECATION")
    private fun showNotification(message: Int) {
        val title = getString(R.string.bridge_tunnel_title)
        val builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
                getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
                Notification.Builder(this, CHANNEL)
            } else {
                Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
            }
        val stop =
            PendingIntent.getService(
                this,
                0,
                Intent(this, TunnelService::class.java).setAction(DISCONNECT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val notification =
            builder
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(getString(message))
                .setContentIntent(openApp())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setUsesChronometer(message != R.string.bridge_tunnel_starting)
                .addAction(R.drawable.ic_notification_close, getString(R.string.bridge_tunnel_disconnect), stop)
                .build()
        startForeground(NOTIFICATION, notification)
    }

    private object Callbacks : CoreCallbackHandler {
        override fun startup() = 0L

        override fun shutdown() = 0L

        override fun onEmitStatus(
            code: Long,
            message: String?,
        ) = 0L
    }

    private companion object {
        const val DISCONNECT = "music.bridge.tunnel.DISCONNECT"
        const val NOTIFICATION = 11808
        const val CHANNEL = "bridge_tunnel"
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

        // API 24 also needs LAN bypass. Split the default routes around private, loopback,
        // shared, link-local and multicast ranges instead of relying on API 33 excludeRoute.
        val INTERNET_ROUTES =
            """
            1.0.0.0/8 2.0.0.0/7 4.0.0.0/6 8.0.0.0/7 11.0.0.0/8 12.0.0.0/6 16.0.0.0/4 32.0.0.0/3
            64.0.0.0/3 96.0.0.0/6 100.0.0.0/10 100.128.0.0/9 101.0.0.0/8 102.0.0.0/7 104.0.0.0/5
            112.0.0.0/5 120.0.0.0/6 124.0.0.0/7 126.0.0.0/8 128.0.0.0/3 160.0.0.0/5 168.0.0.0/8
            169.0.0.0/9 169.128.0.0/10 169.192.0.0/11 169.224.0.0/12 169.240.0.0/13 169.248.0.0/14
            169.252.0.0/15 169.255.0.0/16 170.0.0.0/7 172.0.0.0/12 172.32.0.0/11 172.64.0.0/10
            172.128.0.0/9 173.0.0.0/8 174.0.0.0/7 176.0.0.0/4 192.0.0.0/9 192.128.0.0/11
            192.160.0.0/13 192.169.0.0/16 192.170.0.0/15 192.172.0.0/14 192.176.0.0/12 192.192.0.0/10
            193.0.0.0/8 194.0.0.0/7 196.0.0.0/6 200.0.0.0/5 208.0.0.0/4
            ::/1 8000::/2 c000::/3 e000::/4 f000::/5 f800::/6 fe00::/9 fec0::/10
            """.trim().split(Regex("\\s+"))
    }
}
