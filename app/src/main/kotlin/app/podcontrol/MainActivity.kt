package app.podcontrol

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.podcontrol.ui.App

class MainActivity : ComponentActivity() {
    private val allowed = mutableStateOf(false)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { connect() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        Pods.init(this)
        setContent {
            val state by Pods.state.collectAsStateWithLifecycle()
            App(state, allowed.value, ::askPermission)
        }
        if (savedInstanceState == null && !hasBluetooth()) askPermission()
    }

    override fun onStart() {
        super.onStart()
        connect()
    }

    private fun askPermission() =
        ask.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS))

    private fun connect() {
        allowed.value = hasBluetooth()
        if (allowed.value) Pods.connectedDevice(this)?.let { PodsService.start(this, it) }
    }
}
