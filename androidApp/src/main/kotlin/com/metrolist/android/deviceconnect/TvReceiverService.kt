package com.metrolist.android.deviceconnect

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.metrolist.android.App
import com.metrolist.android.playback.MusicService
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.*

class TvBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (context.getSharedPreferences("bridge_tv", Context.MODE_PRIVATE).getBoolean("listen", false))
            TvReceiverService.update(context, true)
    }
}

class TvReceiverService : Service() {
    companion object {
        private const val CHANNEL = "bridge_tv_connect"
        fun update(context: Context, enabled: Boolean) {
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
            val intent = Intent(context, TvReceiverService::class.java)
            val listen = enabled && AndroidDeviceConnect.canUseLocalNetwork(context)
            context.getSharedPreferences("bridge_tv", Context.MODE_PRIVATE).edit().putBoolean("listen", listen).apply()
            if (!listen) {
                context.stopService(intent)
                return
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: RuntimeException) {
                Log.w("BridgeTV", "Cannot start until the next foreground launch", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            Log.i("BridgeTV", "Playback service connected")
        }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Device Connect", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Metrolist · Device Connect")
            .setContentText(android.os.Build.MODEL)
            .setOngoing(true)
        val openPlayer = Intent(this, com.metrolist.android.MainActivity::class.java)
            .setAction(MusicService.ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        notification.setContentIntent(PendingIntent.getActivity(this, 0, openPlayer, PendingIntent.FLAG_IMMUTABLE))
        startForeground(28451, notification.build())
        scope.launch {
            try {
                val app = application as App
                app.startup.await()
                if (!app.onboardingManager.isComplete || !Settings.shared.deviceConnectEnabled ||
                    !AndroidDeviceConnect.canUseLocalNetwork(app)) {
                    stopSelf()
                    return@launch
                }
                bound = bindService(Intent(app, MusicService::class.java).putExtra("internal_bind", true),
                    connection, Context.BIND_AUTO_CREATE)
                val manager = AndroidDeviceConnect.manager
                manager.restoreIfEnabled(app, true)
                var previous: Boolean? = null
                manager.state.collect { state ->
                    if (!Settings.shared.deviceConnectEnabled) stopSelf()
                    if (previous != state.serverRunning) {
                        previous = state.serverRunning
                        Log.i("BridgeTV", "Listening=" + state.serverRunning)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BridgeTV", "Receiver startup failed", e)
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onDestroy() {
        scope.cancel()
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}
