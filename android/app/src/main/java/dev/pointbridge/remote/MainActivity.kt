package dev.pointbridge.remote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dev.pointbridge.remote.ui.AppRoot
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav

class MainActivity : ComponentActivity() {
    private lateinit var nav: Nav
    private val app get() = application as PointbridgeApp
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nav = Nav(app, lifecycleScope)
        edgeToEdge(dark = true)
        setContent {
            AppRoot(nav) { palette -> edgeToEdge(!palette.light) }
        }
        handle(intent)
    }

    private fun edgeToEdge(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(style, style)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.data?.takeIf { it.scheme == "pointbridge" }?.let { uri ->
            val pairing = dev.pointbridge.remote.net.Pairing.parse(uri.toString())
            // Debug builds can pair straight from adb: am start -d 'pointbridge://pair?…' --ez autopair true
            if (BuildConfig.DEBUG && intent.getBooleanExtra("autopair", false) && pairing != null) app.remote.pair(pairing)
            else nav.dialog = Dialog.PairLink(uri.toString())
        }
        intent.getStringExtra(EXTRA_CHAT)?.let { nav.openChat(it) }
        intent.getStringExtra(EXTRA_TAB)?.let { name -> dev.pointbridge.remote.ui.Tab.entries.firstOrNull { it.name == name }?.let { nav.tab = it } }
    }

    override fun onStart() {
        super.onStart()
        app.remote.hold(HOLDER)
        app.syncService()
        if (Build.VERSION.SDK_INT >= 33 && app.remote.pairing.value != null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStop() {
        app.remote.release(HOLDER)
        super.onStop()
    }

    companion object {
        const val HOLDER = "activity"
        const val EXTRA_CHAT = "chat"
        /** Debug/screenshot aid: open a tab by name (NODES, EXPLORER, CHATS, SETTINGS). */
        const val EXTRA_TAB = "tab"
    }
}
