package app.podcontrol

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.IBinder
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.temporal.ChronoUnit

fun Context.hasBluetooth() =
    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

/** AirPods linked to the phone: wake up. */
class LinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED || !context.hasBluetooth()) return
        if (intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, 0) == BluetoothDevice.TRANSPORT_LE) return
        val d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (Pods.isAirPods(d)) PodsService.start(context, d)
    }
}

/** Runs only while the AirPods are linked to this phone. */
@SuppressLint("MissingPermission")
class PodsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var audio: AudioManager
    private lateinit var spatial: SpatialEffect
    private var device: BluetoothDevice? = null
    private val earPause = EarPause()

    private val gone = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_TURNING_OFF) stopSelf()
                return
            }
            if (i.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, 0) == BluetoothDevice.TRANSPORT_LE) return
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (d == device) stopSelf()
        }
    }
    private val modeListener = AudioManager.OnModeChangedListener { Pods.setInCall(it != AudioManager.MODE_NORMAL) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Pods.init(this)
        audio = getSystemService(AudioManager::class.java)
        spatial = SpatialEffect(this).also { it.register() }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "AirPods status", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(gone, IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED).apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }, RECEIVER_EXPORTED)
        audio.addOnModeChangedListener(mainExecutor, modeListener)
        Pods.setInCall(audio.mode != AudioManager.MODE_NORMAL)
        audio.registerAudioPlaybackCallback(playback, null)
        playback.onPlaybackConfigChanged(audio.activePlaybackConfigurations)
        Pods.onStem = ::perform
        Pods.onWorn = { worn -> scope.launch { wornChanged(worn) } }
        scope.launch {
            Pods.state.map { it.link }.distinctUntilChanged().collect { link ->
                val now = SystemClock.elapsedRealtime()
                if (link == Link.READY) earPause.linked(now) else earPause.lost(now)
                log("link ${link.name.lowercase()}")
            }
        }
        scope.launch {
            Pods.state.map { Triple(it.battery, it.noise, it.link) }.distinctUntilChanged().collect {
                getSystemService(NotificationManager::class.java).notify(ID, notification())
                TileService.requestListeningState(this@PodsService, ComponentName(this@PodsService, NoiseTileService::class.java))
            }
        }
        scope.launch {
            Pods.state.map { it.spatial.on to it.spatial.strength }.distinctUntilChanged()
                .collect { (on, strength) -> spatial.apply(on, strength) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) { // permission taken away, or Android refused a background start
            Log.w("PodControl", "cannot run in foreground", e)
            stopSelf(); return START_NOT_STICKY
        }
        val d = intent?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: Pods.connectedDevice(this)
        if (d == null) { stopSelf(); return START_NOT_STICKY }
        device = d
        Pods.start(d, onGone = ::stopSelf)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        Pods.onStem = {}
        Pods.onWorn = {}
        Pods.stop()
        spatial.release()
        audio.removeOnModeChangedListener(modeListener)
        audio.unregisterAudioPlaybackCallback(playback)
        unregisterReceiver(gone)
        TileService.requestListeningState(this, ComponentName(this, NoiseTileService::class.java))
        super.onDestroy()
    }

    private fun perform(a: StemAction) {
        when (a) {
            StemAction.PLAY_PAUSE -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            StemAction.NEXT -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
            StemAction.PREVIOUS -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            StemAction.VOLUME_UP -> volume(AudioManager.ADJUST_RAISE)
            StemAction.VOLUME_DOWN -> volume(AudioManager.ADJUST_LOWER)
            StemAction.MUTE -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            StemAction.NOISE, StemAction.NONE -> Unit
        }
    }

    private var mediaActive = false
    private var mediaStoppedAt = Long.MIN_VALUE / 2
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val active = configs.any { it.audioAttributes.usage in MEDIA }
            if (mediaActive && !active) mediaStoppedAt = SystemClock.elapsedRealtime()
            mediaActive = active
        }
    }

    private fun wornChanged(worn: Int) {
        val now = SystemClock.elapsedRealtime()
        val calling = audio.mode != AudioManager.MODE_NORMAL
        // The AirPods or the player may stop the music just before we hear about the bud.
        val playing = !calling && (audio.isMusicActive || now - mediaStoppedAt < JUST_STOPPED)
        val act = earPause.onWorn(worn, playing, now)
        val on = Pods.state.value.earPause
        if (on && !calling) when (act) {
            EarPause.Do.PAUSE -> key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            EarPause.Do.PLAY -> key(KeyEvent.KEYCODE_MEDIA_PLAY)
            null -> Unit
        }
        log("$worn in ear, " + (if (playing) "music on" else "music off") + (if (calling) ", call mode ${audio.mode}" else "") +
            " → " + if (!on) "turned off" else act?.name?.lowercase() ?: "nothing")
    }

    private fun log(line: String) = Pods.logEar("${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)}  $line")

    private fun key(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun volume(direction: Int) =
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)

    private fun notification(): Notification {
        val s = Pods.state.value
        val levels = Part.entries.mapNotNull { p ->
            s.battery[p]?.takeIf { it.present }?.let { "${p.label} ${it.level}%${if (it.charging) " ⚡" else ""}" }
        }.joinToString("  ·  ")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_pods)
            .setContentTitle(levels.ifEmpty { if (s.link == Link.FAILED) "No answer from AirPods" else "Connecting…" })
            .setContentText(s.noise?.label ?: s.name)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL = "status"
        private const val ID = 1
        /** Short, so that pausing by hand and then taking a bud out does not count. */
        private const val JUST_STOPPED = 1_000L
        private val MEDIA = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)

        fun start(c: Context, d: BluetoothDevice) {
            try {
                c.startForegroundService(Intent(c, PodsService::class.java).putExtra(BluetoothDevice.EXTRA_DEVICE, d))
            } catch (e: IllegalStateException) {
                Log.w("PodControl", "background start refused", e)
            }
        }
    }
}
