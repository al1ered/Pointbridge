package dev.pointbridge.remote.ui.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Attachment
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.theme.pal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A decoded full image and the pixel size of the file it came from (marks are in those pixels). */
class FullImage(val bitmap: ImageBitmap, val size: IntSize)

/** Thumbnails and full images from the PC, cached in memory and in the app's cache folder. */
object MediaCache {
    private val memory = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val locks = ConcurrentHashMap<String, Mutex>()
    @Volatile private var lastFull: Pair<String, FullImage>? = null

    /** Thumbnail sizes asked of the PC, so the same picture isn't fetched at many sizes. */
    fun bucket(px: Int): Int = listOf(320, 640, 1080, 1600).firstOrNull { it >= px } ?: 1600

    fun peekThumb(id: String, px: Int): ImageBitmap? = memory.get("t:$id@$px")

    suspend fun thumb(context: Context, remote: Remote, a: Attachment, px: Int): ImageBitmap? {
        val key = "t:${a.id}@$px"
        memory.get(key)?.let { return it }
        return locks.getOrPut(key) { Mutex() }.withLock {
            memory.get(key) ?: withContext(Dispatchers.IO) {
                val file = File(context.cacheDir, "thumbs/" + safe(a.id) + "@" + px + ".jpg")
                val bytes = if (file.isFile) file.readBytes() else try {
                    remote.thumbnail(a.id, px).also { runCatching { file.parentFile?.mkdirs(); file.writeBytes(it) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()?.also { memory.put(key, it) }
            }
        }
    }

    /** The system's preview of a picked photo or video, before it has reached the PC. */
    suspend fun local(context: Context, uri: Uri, px: Int): ImageBitmap? {
        val key = "l:$uri@$px"
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, android.util.Size(px, px), null).asImageBitmap() }.getOrNull()?.also { memory.put(key, it) }
        }
    }

    /** The whole image, downloaded and decoded at most [max] pixels on its longer side. */
    suspend fun full(context: Context, remote: Remote, a: Attachment, max: Int = 4096): FullImage? {
        lastFull?.let { (id, image) -> if (id == a.id) return image }
        val file = remote.attachmentFile(a)
        return withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > max) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.HARDWARE }
            val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return@withContext null
            FullImage(bitmap.asImageBitmap(), IntSize(bounds.outWidth, bounds.outHeight)).also { lastFull = a.id to it }
        }
    }

    private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
}

/** An attachment's thumbnail from the PC, fading in over a plain plate; the file kind's icon when there is none. */
@Composable
fun AttachmentImage(nav: Nav, a: Attachment, px: Int, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val size = MediaCache.bucket(px)
    var image by remember(a.id, size) { mutableStateOf(MediaCache.peekThumb(a.id, size)) }
    var missing by remember(a.id, size) { mutableStateOf(false) }
    if (image == null && !missing) LaunchedEffect(a.id, size) {
        image = MediaCache.thumb(context, nav.remote, a, size)
        missing = image == null
    }
    val shown by animateFloatAsState(if (image != null) 1f else 0f, tween(200), label = "thumb")
    Box(modifier.background(pal.c(0xff1a1a1a)), contentAlignment = Alignment.Center) {
        image?.let {
            Image(it, a.name, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, contentScale = contentScale, filterQuality = FilterQuality.Medium)
        }
        if (missing) Icon(if (a.video) R.drawable.ic_file_video else R.drawable.ic_image, pal.text3, 22.dp)
    }
}

/** A picked file's system preview while it uploads. */
@Composable
fun LocalImage(uri: Uri, px: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var image by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri) { image = MediaCache.local(context, uri, px) }
    val shown by animateFloatAsState(if (image != null) 1f else 0f, tween(200), label = "local")
    Box(modifier.background(pal.c(0xff1a1a1a))) {
        image?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium) }
    }
}

/** Downloads [a] and hands it to another app: to view it, or ([share]) to send or save it. */
suspend fun handOff(nav: Nav, context: Context, a: Attachment, share: Boolean) {
    val file = try {
        nav.remote.attachmentFile(a)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        nav.toast("Couldn't download ${a.name}: " + Remote.describe(e), ToastKind.WARN)
        return
    }
    val uri = try {
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    } catch (e: IllegalArgumentException) {
        nav.toast("Couldn't hand ${a.name} to another app.", ToastKind.WARN)
        return
    }
    val type = a.type.ifBlank { "application/octet-stream" }
    val intent = if (share) Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
    else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(if (share) Intent.createChooser(intent, a.name) else intent)
    } catch (_: ActivityNotFoundException) {
        nav.toast("No app on this phone opens ${a.name}", ToastKind.WARN)
    }
}
