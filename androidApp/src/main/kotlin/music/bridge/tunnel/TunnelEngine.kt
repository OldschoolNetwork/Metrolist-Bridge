package music.bridge.tunnel

import android.content.Context
import android.content.Intent
import android.os.Build
import go.Seq
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import libv2ray.Libv2ray
import java.util.UUID

object TunnelEngine {
    // Keep credentials in this process. Neither a service Intent nor a saved instance state contains them.
    internal class Request(
        val outbound: String,
        val vpn: Boolean,
    )

    @Volatile
    internal var request: Request? = null
        private set

    private val state = MutableStateFlow("off")
    val status: StateFlow<String> = state.asStateFlow()

    @get:JvmStatic
    val proxyPassword: String by lazy { UUID.randomUUID().toString() }

    private fun startupPrefs(context: Context) =
        context.getSharedPreferences("bridge_proxy_startup", Context.MODE_PRIVATE)

    internal fun autoStartEnabled(context: Context) = startupPrefs(context).getBoolean("enabled", false)

    internal fun setAutoStart(context: Context, enabled: Boolean) {
        startupPrefs(context).edit().putBoolean("enabled", enabled).apply()
    }

    // Only explicit app launches may start a tunnel. TV discovery, boot and
    // background jobs must not bring up a proxy or prompt for VPN consent.
    internal suspend fun onAppLaunch(context: Context) {
        val app = context.applicationContext
        if (request != null || !autoStartEnabled(app)) return
        val saved = withContext(Dispatchers.IO) {
            try {
                SubscriptionStore(app).read()
            } catch (_: Exception) {
                null
            }
        } ?: return
        if (saved.vpn) return
        val server = saved.server ?: return
        synchronized(this) {
            if (request == null && autoStartEnabled(app)) {
                start(app, server.outbound, vpn = false)
            }
        }
    }

    @Synchronized
    fun start(
        context: Context,
        outbound: String,
        vpn: Boolean,
    ) {
        val app = context.applicationContext
        val service = Intent(app, TunnelService::class.java)
        request = Request(outbound, vpn)
        state.value = "starting"
        try {
            val component =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(service)
                } else {
                    app.startService(service)
                }
            checkNotNull(component)
        } catch (_: RuntimeException) {
            request = null
            state.value = "error"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching { app.startService(service) }
        }
    }

    @Synchronized
    internal fun switchServer(context: Context, expected: Request, outbound: String) {
        if (request === expected) start(context, outbound, expected.vpn)
    }

    @Synchronized
    fun stop(context: Context) {
        val wasRunning = request != null
        request = null
        state.value = "off"
        if (wasRunning) {
            // Android may still be bound to VpnService. Ask it to release the TUN before stopSelf.
            val service = Intent(context, TunnelService::class.java)
            try {
                context.startService(service)
            } catch (_: RuntimeException) {
                context.stopService(service)
            }
        }
    }

    @Synchronized
    internal fun connected(session: Request) {
        if (request === session) state.value = if (session.vpn) "vpn" else "proxy"
    }

    @Synchronized
    internal fun finish(
        session: Request,
        failed: Boolean = false,
    ) {
        if (request !== session) return
        request = null
        state.value = if (failed) "error" else "off"
    }

    private val probeDispatcher = Dispatchers.IO.limitedParallelism(3)
    private var initialized = false

    @Synchronized
    internal fun initialize(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        Seq.setContext(app)
        Libv2ray.initCoreEnv(app.noBackupFilesDir.absolutePath, "")
        initialized = true
    }

    suspend fun test(
        context: Context,
        outbound: String,
    ): Long =
        withContext(probeDispatcher) {
            try {
                initialize(context)
                // Native probes use a separate outbound-only instance with a 12 s deadline.
                Libv2ray.measureOutboundDelay(TunnelConfig.probe(outbound), TunnelConfig.PROBE_URL)
            } catch (_: Exception) {
                -1L
            } catch (_: LinkageError) {
                -1L
            }
        }
}
