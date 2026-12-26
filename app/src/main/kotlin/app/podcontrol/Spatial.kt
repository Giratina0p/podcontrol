@file:Suppress("DEPRECATION") // Virtualizer has no replacement a normal app may use

package app.podcontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.media.audiofx.Virtualizer
import android.util.Log

data class SpatialState(
    val on: Boolean = false,
    /** 0..1000 */
    val strength: Int = 700,
    val active: String? = null,
)

/**
 * Widens stereo on the phone. AirPods have no spatial switch: on iPhones too, the phone renders it.
 * Tries every app's sound at once; if Android refuses, falls back to players that announce themselves.
 */
class SpatialEffect(private val context: Context) : BroadcastReceiver() {
    private val sessions = mutableMapOf<Int, String>()
    private val effects = mutableMapOf<Int, Virtualizer>()
    private var on = false
    private var strength = 0

    fun register() {
        val f = IntentFilter(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        context.registerReceiver(this, f, Context.RECEIVER_EXPORTED)
    }

    fun release() {
        runCatching { context.unregisterReceiver(this) }
        apply(false, 0)
    }

    override fun onReceive(c: Context, i: Intent) {
        val id = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
        if (id == 0) return
        if (i.action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION) {
            sessions[id] = i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) ?: "player"
        } else {
            sessions.remove(id)
            effects.remove(id)?.release()
        }
        apply(on, strength)
    }

    fun apply(on: Boolean, strength: Int) {
        this.on = on; this.strength = strength
        if (!on) {
            effects.values.forEach { it.release() }
            effects.clear()
        } else {
            if (0 !in effects) attach(0)
            if (0 !in effects) sessions.keys.filter { it !in effects }.forEach(::attach)
            effects.values.forEach { e -> runCatching { if (e.strengthSupported) e.setStrength(strength.toShort()) } }
        }
        val active = when {
            !on -> null
            0 in effects -> "Active on all media"
            effects.isNotEmpty() -> "Active on ${effects.size} player(s)"
            !supported() -> "This phone has no such effect. Use Dolby Atmos below."
            else -> "Waiting. Restart playback in a music app."
        }
        Pods.updateSpatial { it.copy(active = active) }
    }

    private fun attach(session: Int) {
        try {
            val v = Virtualizer(0, session)
            runCatching { v.forceVirtualizationMode(Virtualizer.VIRTUALIZATION_MODE_BINAURAL) }
            if (v.setEnabled(true) == AudioEffect.SUCCESS) effects[session] = v else v.release()
        } catch (e: RuntimeException) {
            Log.i("PodControl", "no virtualizer on session $session: ${e.message}")
        }
    }

    private fun supported() = runCatching {
        AudioEffect.queryEffects().any { it.type == AudioEffect.EFFECT_TYPE_VIRTUALIZER }
    }.getOrDefault(false)
}
