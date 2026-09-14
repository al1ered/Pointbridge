package dev.pointbridge.remote.ui.pair

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.pointbridge.remote.ui.Dialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Pairing
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.net.Unauthorized
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Label
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

@Composable
fun PairScreen(nav: Nav) {
    val p = pal
    val context = LocalContext.current
    var manual by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(Pairing.DEFAULT_PORT.toString()) }
    var token by remember { mutableStateOf("") }

    val activity = context as? Activity
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        when {
            allowed -> scanning = true
            // Denied with "don't ask again", or denied twice: Android no longer shows its prompt.
            activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA) ->
                nav.dialog = Dialog.Confirm(
                    "Camera access is blocked",
                    "Android won't ask again. Allow the camera for Pointbridge in its app settings, or enter the address instead.",
                    "Open settings",
                ) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            else -> error = "Pointbridge needs the camera to scan the code. You can enter the address instead."
        }
    }

    /** Opens the scanner once camera access is granted, explaining why it's needed before Android asks. */
    fun scan() {
        error = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            scanning = true
            return
        }
        nav.dialog = Dialog.Confirm(
            "Allow camera access",
            "Pointbridge uses the camera only to read the pairing code on your PC's screen. Nothing is recorded or sent anywhere.",
            "Allow camera",
        ) { runCatching { cameraPermission.launch(Manifest.permission.CAMERA) }.onFailure { error = "Couldn't ask for camera access: ${it.message}" } }
    }

    fun connect(pairing: Pairing) {
        busy = true
        error = null
        nav.launch {
            try {
                val (_, hello) = nav.remote.hello(pairing)
                nav.remote.pair(pairing.copy(name = if (pairing.name == pairing.hosts.first()) hello.name.ifBlank { pairing.name } else pairing.name))
                nav.app.syncService()
                nav.toast("Paired with ${hello.name.ifBlank { pairing.name }}", ToastKind.OK)
            } catch (e: Unauthorized) {
                error = "The PC rejected this code. Open Connect phone on the PC and scan the code shown there."
            } catch (e: Exception) {
                error = Remote.describe(e)
            } finally {
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(56.dp))
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(p.panel), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.logo), null, Modifier.size(40.dp), colorFilter = ColorFilter.tint(p.c(0xfffefefe)))
        }
        Spacer(Modifier.height(24.dp))
        Txt("Connect to Pointbridge", 24.sp, p.text, FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Txt("Run your team, read the code and follow every chat from your phone.", Size.body, p.text3, maxLines = 3)
        Spacer(Modifier.height(28.dp))

        Step(1, "Turn on Tailscale", "On this phone and on your PC, signed in to the same account.")
        Step(2, "Open Connect phone on the PC", "It's in the left rail in Pointbridge. Switch phone access on.")
        Step(3, "Scan the code", "Here, or with your camera app. The phone connects over Tailscale; nothing is exposed to the internet.")

        Spacer(Modifier.height(24.dp))
        Button("Scan QR code", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, icon = R.drawable.ic_scan, enabled = !busy, height = 50.dp) { scan() }
        Spacer(Modifier.height(10.dp))
        Button(if (manual) "Hide manual entry" else "Enter the address instead", Modifier.fillMaxWidth(), kind = ButtonKind.GHOST, enabled = !busy) { manual = !manual }

        AnimatedVisibility(manual, enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.padding(top = 12.dp)) {
                Label("PC address")
                Field(host, { host = it.trim() }, placeholder = "100.x.y.z, or a pointbridge:// link", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Spacer(Modifier.height(14.dp))
                Row {
                    Column(Modifier.width(110.dp)) {
                        Label("Port")
                        Field(port, { port = it.filter(Char::isDigit).take(5) }, keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Label("Pairing code")
                        Field(token, { token = it.trim() }, placeholder = "From the Connect phone dialog", mono = true)
                    }
                }
                Spacer(Modifier.height(16.dp))
                val link = Pairing.parse(host)
                Button("Connect", Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, enabled = !busy && (link != null || (host.isNotBlank() && token.isNotBlank()))) {
                    if (link != null) connect(link) else {
                        val hosts = host.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                        connect(Pairing(hosts, port.toIntOrNull() ?: Pairing.DEFAULT_PORT, token, hosts.first()))
                    }
                }
            }
        }

        if (busy || error != null) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.Top) {
                if (busy) Spinner(16.dp) else Icon(R.drawable.ic_circle_alert, p.amber, 17.dp)
                Spacer(Modifier.width(10.dp))
                Txt(if (busy) "Connecting…" else error!!, Size.secondary, if (busy) p.text2 else p.amber, maxLines = 5)
            }
        }
        Spacer(Modifier.height(32.dp))
    }
    if (scanning) {
        QrScanner(
            onCode = { text ->
                val pairing = Pairing.parse(text)
                if (pairing != null) {
                    scanning = false
                    connect(pairing)
                }
                pairing != null
            },
            onClose = { scanning = false },
        )
    }
    }
}

@Composable
private fun Step(n: Int, title: String, text: String) {
    val p = pal
    Row(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(p.raised), contentAlignment = Alignment.Center) {
            Txt(n.toString(), Size.small, p.text2, FontWeight.SemiBold)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(top = 3.dp)) {
            Txt(title, Size.body, p.text, FontWeight.Medium)
            Spacer(Modifier.height(3.dp))
            Txt(text, Size.secondary, p.text3, maxLines = 3)
        }
    }
}
