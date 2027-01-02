package io.streamdeckdroid.app

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.net.wifi.WifiManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.media.EngineState
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.StreamEngine
import io.streamdeckdroid.media.android.CaptureController
import io.streamdeckdroid.media.android.ThermalMonitor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Mantiene vivo el directo. Debe arrancarse con la app visible (permisos "while-in-use"). */
@AndroidEntryPoint
class StreamingService : Service() {
    @Inject lateinit var engine: StreamEngine
    @Inject lateinit var accounts: AccountRepository
    @Inject lateinit var capture: CaptureController
    @Inject lateinit var session: AndroidSessionController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var thermalJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SCREEN -> startScreen(intent)
            ACTION_LIVE -> goLive(intent)
            ACTION_STOP -> shutdown()
            ACTION_CONTROLS -> session.setControls(!session.controlsVisible.value)
            else -> stopSelf()
        }
        // No reiniciar solo: el consentimiento de captura no sobrevive a la muerte del proceso.
        return START_NOT_STICKY
    }

    private fun startScreen(intent: Intent) {
        // Orden obligatorio: consentimiento -> startForeground(mediaProjection) -> getMediaProjection.
        if (!foreground(withProjection = true)) {
            capture.screenError.value = "Android no permitió iniciar la captura"
            return
        }
        runCatching {
            val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(EXTRA_DATA)
            val manager = getSystemService(MediaProjectionManager::class.java)
            val token = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, checkNotNull(data)))
            capture.startScreen(token)
        }.onFailure { capture.screenError.value = "No se pudo capturar la pantalla (${it.javaClass.simpleName})" }
    }

    private fun goLive(intent: Intent) {
        if (!foreground(withProjection = capture.projection != null)) return
        val config = StreamConfig(
            width = intent.getIntExtra("w", 1280),
            height = intent.getIntExtra("h", 720),
            fps = intent.getIntExtra("fps", 30),
            videoKbps = intent.getIntExtra("kbps", 3000),
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "streamdeck:live")
            .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        // Evita que el Wi-Fi entre en ahorro de energía a mitad del directo.
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            wifiLock = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "streamdeck:live")
                .apply { setReferenceCounted(false); acquire() }
        }
        scope.launch {
            accounts.load()
            engine.start(config, accounts.destinations.value)
            if (engine.status.value.state == EngineState.ERROR) {
                // Conservar el mensaje de error en la UI y soltar el servicio si no hay captura.
                if (capture.projection == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                return@launch
            }
            thermalJob?.cancel()
            thermalJob = launch {
                launch {
                    while (true) {
                        delay(2_000)
                        engine.onNetworkTick(SystemClock.elapsedRealtime())
                    }
                }
                ThermalMonitor(this@StreamingService).statuses().collect { engine.onThermalStatus(it, SystemClock.elapsedRealtime()) }
            }
        }
    }

    /** Declara solo los tipos cuyo permiso está concedido; si no, Android 14+ lanza SecurityException. */
    private fun foreground(withProjection: Boolean): Boolean {
        var types = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(Manifest.permission.CAMERA)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (granted(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= 29 && withProjection) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), types) }
            .onFailure { stopSelf() }.isSuccess
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Directo", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, StreamingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val controls = PendingIntent.getService(this, 1, Intent(this, StreamingService::class.java).setAction(ACTION_CONTROLS), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("GUSSTREAM activo")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Detener", stop).build())
            .addAction(Notification.Action.Builder(null, "Botón flotante", controls).build())
            .build()
    }

    private fun shutdown() {
        engine.stop()
        capture.stopScreen()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        engine.stop()
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_LIVE = "live"
        private const val ACTION_STOP = "stop"
        private const val ACTION_CONTROLS = "controls"
        private const val ACTION_SCREEN = "screen"
        private const val EXTRA_DATA = "projection"
        private const val CHANNEL = "live"
        private const val NOTIFICATION_ID = 1

        private fun intent(context: Context, action: String) = Intent(context, StreamingService::class.java).setAction(action)

        fun goLive(context: Context, config: StreamConfig) {
            ContextCompat.startForegroundService(
                context,
                intent(context, ACTION_LIVE).putExtra("w", config.width).putExtra("h", config.height)
                    .putExtra("fps", config.fps).putExtra("kbps", config.videoKbps),
            )
        }

        fun startScreen(context: Context, projectionData: Intent) {
            ContextCompat.startForegroundService(context, intent(context, ACTION_SCREEN).putExtra(EXTRA_DATA, projectionData))
        }

        fun stop(context: Context) { context.startService(intent(context, ACTION_STOP)) }
    }
}
