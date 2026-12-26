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
import android.media.AudioManager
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
        Pods.onStem = ::perform
        Pods.onWorn = { worn -> scope.launch { wornChanged(worn) } }
        scope.launch {
            // After a reconnect the old bud count means nothing.
            Pods.state.map { it.link to it.earPause }.distinctUntilChanged().collect { (link, on) ->
                if (link != Link.READY || !on) earPause.reset()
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

    private fun wornChanged(worn: Int) {
        if (!Pods.state.value.earPause) return
        // Always track the count, but leave calls alone.
        val playing = audio.isMusicActive && audio.mode == AudioManager.MODE_NORMAL
        when (earPause.onWorn(worn, playing, SystemClock.elapsedRealtime())) {
            EarPause.Do.PAUSE -> key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            EarPause.Do.PLAY -> if (audio.mode == AudioManager.MODE_NORMAL) key(KeyEvent.KEYCODE_MEDIA_PLAY)
            null -> Unit
        }
    }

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

        fun start(c: Context, d: BluetoothDevice) {
            try {
                c.startForegroundService(Intent(c, PodsService::class.java).putExtra(BluetoothDevice.EXTRA_DEVICE, d))
            } catch (e: IllegalStateException) {
                Log.w("PodControl", "background start refused", e)
            }
        }
    }
}
