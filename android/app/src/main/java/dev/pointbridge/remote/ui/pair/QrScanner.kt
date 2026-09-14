package dev.pointbridge.remote.ui.pair

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Size as CameraSize
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.QrDecode
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Size as TextSize
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The pairing code scanner: the back camera with a viewfinder, decoding frames with ZXing on a background
 * thread. [onCode] gets each code read; return true to accept it (the scanner stops), false to keep looking.
 */
@Composable
fun QrScanner(onCode: (String) -> Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val granted = remember { ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    var notice by remember { mutableStateOf<String?>(null) }
    val accept by rememberUpdatedState(onCode)
    // The pairing screen asks for the camera first; if access went away meanwhile, just close.
    LaunchedEffect(granted) { if (!granted) onClose() }
    LaunchedEffect(notice) { if (notice != null) { delay(2200); notice = null } }
    BackHandler(onBack = onClose)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
            AndroidView({ preview }, Modifier.fillMaxSize())
            DisposableEffect(lifecycle) {
                val done = AtomicBoolean(false)
                val executor = Executors.newSingleThreadExecutor { Thread(it, "pairing-scanner").apply { isDaemon = true } }
                var provider: ProcessCameraProvider? = null
                var analysis: ImageAnalysis? = null
                var buffer: ByteArray? = null
                var lastNotice = 0L
                val providerFuture = runCatching { ProcessCameraProvider.getInstance(context) }
                    .onFailure { notice = "The camera couldn't start: ${it.message}" }.getOrNull()
                providerFuture?.addListener({
                    // The scanner may have closed before the camera was ready.
                    if (done.get()) return@addListener
                    val cameras = runCatching { providerFuture.get() }.getOrElse { notice = "The camera couldn't start: ${it.message}"; return@addListener }
                    provider = cameras
                    val selector = ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(CameraSize(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build()
                    val show = Preview.Builder().setResolutionSelector(selector).build().also { it.surfaceProvider = preview.surfaceProvider }
                    val frames = ImageAnalysis.Builder()
                        .setResolutionSelector(selector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()
                    analysis = frames
                    frames.setAnalyzer(executor) { image ->
                        try {
                            if (done.get()) return@setAnalyzer
                            val plane = image.planes[0]
                            val y = QrDecode.luminance(plane.buffer, image.width, image.height, plane.rowStride, buffer).also { buffer = it }
                            val text = QrDecode.decode(y, image.width, image.height) ?: return@setAnalyzer
                            ContextCompat.getMainExecutor(context).execute {
                                if (done.get()) return@execute
                                if (accept(text)) done.set(true)
                                else if (System.currentTimeMillis() - lastNotice > 2500) {
                                    lastNotice = System.currentTimeMillis()
                                    notice = "That QR code isn't a Pointbridge pairing code"
                                }
                            }
                        } catch (e: Throwable) {
                            // An odd frame must never take the app down; the next one gets a fresh try.
                        } finally {
                            image.close()
                        }
                    }
                    runCatching {
                        cameras.unbindAll()
                        cameras.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, show, frames)
                    }.onFailure { notice = "The camera couldn't start: ${it.message}" }
                }, ContextCompat.getMainExecutor(context))
                onDispose {
                    done.set(true)
                    runCatching { analysis?.clearAnalyzer() }
                    runCatching { provider?.unbindAll() }
                    // CameraX can still hand over a frame it had queued; shutting the thread down at once would
                    // reject it and crash, so let it drain first.
                    Handler(Looper.getMainLooper()).postDelayed({ executor.shutdown() }, 1500)
                }
            }
            Viewfinder()
        }

        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_x, tint = Color.White, iconSize = 22.dp, size = 48.dp, onClick = onClose)
            Spacer(Modifier.width(4.dp))
            Txt("Scan the pairing code", TextSize.name, Color.White, FontWeight.Medium)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 32.dp, end = 32.dp, bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val text = notice ?: "In Pointbridge on your PC, open Connect phone in the left rail."
            Txt(text, TextSize.secondary, if (notice != null) Color(0xfffbbf24) else Color.White.copy(alpha = .75f), maxLines = 3,
                style = style(TextSize.secondary).copy(textAlign = TextAlign.Center))
        }
    }
}

/** Dims everything but a rounded square in the middle and outlines it. */
@Composable
private fun Viewfinder() {
    Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val side = size.minDimension * .68f
        val topLeft = Offset((size.width - side) / 2, (size.height - side) / 2 - size.height * .04f)
        val radius = CornerRadius(side * .09f)
        drawRect(Color.Black.copy(alpha = .55f))
        drawRoundRect(Color.Transparent, topLeft, Size(side, side), radius, blendMode = BlendMode.Clear)
        drawRoundRect(Color.White.copy(alpha = .9f), topLeft, Size(side, side), radius, style = Stroke(2.dp.toPx()))
    }
}
