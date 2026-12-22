package io.github.sirruf.ember.ui

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Camera (double press, as rabbitOS «vision»). The R1 has one rotating camera that the system shows as
 * back or front depending on where it looks; the wheel switches between them. Each change of [shots]
 * takes a photo into files/photos (kept on the device for now).
 */
@Composable
fun CameraScreen(front: Boolean, shots: Int, forChat: Boolean = false, onNote: (String) -> Unit, onSaved: (String) -> Unit = {},
                 qr: String? = null, onQr: (String) -> Unit = {}, qrArmed: Boolean = false,
                 last: String? = null, thumb: Boolean = false, thumbSel: Boolean = false, menu: Boolean = false, menuIndex: Int = 0,
                 frozen: Boolean = false, onThumbGone: () -> Unit = {}, onThumbTap: () -> Unit = {}, onTranslate: (String) -> Unit = {},
                 onAsk: (String) -> Unit = {}) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val note by rememberUpdatedState(onNote)
    val saved by rememberUpdatedState(onSaved)
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    val seen by rememberUpdatedState(onQr)
    // QR on the fly: a new code shows its card; one just hidden (wheel) stays quiet for a while.
    val shown = remember { java.util.concurrent.atomic.AtomicReference<String?>(null) }
    val quiet = remember { java.util.concurrent.ConcurrentHashMap<String, Long>() }
    LaunchedEffect(qr) {
        val was = shown.getAndSet(qr)
        if (qr == null && was != null) quiet[was] = System.currentTimeMillis() + 10_000
    }

    DisposableEffect(owner, front) {
        var provider: ProcessCameraProvider? = null
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val decoder = io.github.sirruf.ember.qr.QrDecoder()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get().also { provider = it }
                val want = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val other = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                val selector = when {
                    p.hasCamera(want) -> want
                    p.hasCamera(other) -> other
                    else -> { note(t("common.no_camera_found")); return@addListener }
                }
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                // The R1's camera has a fixed focus and 640×480 is too coarse for a dense code (a vCard): look at 1280×960.
                val analysis = androidx.camera.core.ImageAnalysis.Builder()
                    .setResolutionSelector(androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                        .setResolutionStrategy(androidx.camera.core.resolutionselector.ResolutionStrategy(android.util.Size(1280, 960),
                            androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                var last = 0L
                analysis.setAnalyzer(executor) { image ->
                    image.use {
                        val now = System.currentTimeMillis()
                        if (now - last < 250) return@use
                        if (last == 0L) android.util.Log.i("R1Qr", "looking at ${it.width}x${it.height}") // a few looks a second are plenty, and keep the CPU for the preview
                        last = now
                        val plane = it.planes[0]
                        val buf = plane.buffer
                        val bytes = ByteArray(buf.remaining()).also(buf::get)
                        val text = decoder.decode(bytes, it.width, it.height, plane.rowStride) ?: return@use
                        if (text == shown.get() || (quiet[text] ?: 0) > now) return@use
                        shown.set(text)
                        ContextCompat.getMainExecutor(context).execute { seen(text) }
                    }
                }
                p.unbindAll()
                // Three uses at once may be more than the camera gives: then without the QR look.
                runCatching { p.bindToLifecycle(owner, selector, preview, ic, analysis) }
                    .onFailure { e -> android.util.Log.w("R1Qr", "no QR look: $e"); p.unbindAll(); p.bindToLifecycle(owner, selector, preview, ic) }
                capture = ic
            } catch (e: Exception) {
                note(t("common.camera", "e" to (e.message ?: e.javaClass.simpleName)))
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose { capture = null; provider?.unbindAll(); executor.shutdown() }
    }

    var handled by remember { mutableStateOf(shots) }
    LaunchedEffect(shots) {
        if (shots == handled) return@LaunchedEffect
        handled = shots
        val ic = capture ?: return@LaunchedEffect
        val dir = File(context.filesDir, "photos").apply { mkdirs() }
        val file = File(dir, "R1_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg")
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    saved(file.absolutePath)
                    // The live look gets only 640×480 here (the R1's screen size caps it); a photo has the detail a dense code needs.
                    Thread {
                        val text = runCatching { io.github.sirruf.ember.qr.QrDecoder().decodeFile(file.path) }.getOrNull()
                        if (text == null) {
                            // Only the last miss, overwritten: readable over USB, to see why a code was not read.
                            runCatching { context.getExternalFilesDir("qr")?.let { d -> file.copyTo(java.io.File(d, "miss.jpg"), overwrite = true) } }
                            return@Thread
                        }
                        android.util.Log.i("R1Qr", "found in the photo")
                        ContextCompat.getMainExecutor(context).execute { if (text != shown.get()) { shown.set(text); seen(text) } }
                    }.start()
                }
                override fun onError(e: ImageCaptureException) = note(t("camera.not_taken"))
            })
    }

    // The shot's thumbnail stays 3 s unless the wheel picked it.
    if (thumb && !thumbSel && !menu) LaunchedEffect(last) { kotlinx.coroutines.delay(3_000); onThumbGone() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        // Hold froze the frame: the shot stays under the voice panel while the question is said.
        if (frozen && last != null) PhotoImage(last, 480, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop)
        CameraFrame(front, forChat, shots, hint = !menu && qr == null && !thumbSel)
        if (thumb && last != null && !menu) Thumbnail(last, thumbSel, onThumbTap)
        if (menu && last != null) ShotMenu(last, menuIndex, onTranslate, onAsk, onThumbGone)
        qr?.let { QrCard(it, qrArmed) }
    }
}

/** The last shot, small in the corner for 3 s: the wheel picks it (a SIGNAL frame), the press or a tap opens its menu. */
@Composable
private fun Thumbnail(path: String, selected: Boolean, onTap: () -> Unit) = OsScale {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, bottom = 52.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(84.dp).border(if (selected) 3.dp else 1.dp, if (selected) Os.Signal else Os.Bone2).osTap(onTap).padding(if (selected) 3.dp else 1.dp)) {
                PhotoImage(path, 84, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop)
            }
            if (selected) OsText(t("camera.thumb.hint"), OsType.Small, Modifier.background(Os.Void.copy(alpha = .7f)).padding(horizontal = 4.dp), color = Os.Signal)
        }
    }
}

/** The shot's menu: translate (the answer in the voice panel), ask (in the chat), delete (a second press). */
@Composable
private fun ShotMenu(path: String, index: Int, onTranslate: (String) -> Unit, onAsk: (String) -> Unit, onGone: () -> Unit) = OsScale {
    val items = listOf(
        MenuItem.Action(t("camera.translate"), id = "translate") { onTranslate(path) },
        MenuItem.Action(t("camera.ask"), "›", id = "ask") { onAsk(path) },
        MenuItem.Action(t("photo.delete"), "✕", id = "delete", confirm = t("delete.ask")) { java.io.File(path).delete(); onGone() },
    )
    Box(Modifier.fillMaxSize()) {
        PhotoImage(path, 480, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop)
        OsHeader(t("common.photo"), null, Modifier.fillMaxWidth().background(Os.Void.copy(alpha = .7f)).padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 8.dp))
        ActionMenuOver(items, index, Modifier.align(Alignment.BottomCenter))
    }
}

/** The QR the camera sees: what it is and what the button will do ([armed]: the second press does it). */
@Composable
private fun QrCard(raw: String, armed: Boolean) = OsScale {
    val a = remember(raw) { io.github.sirruf.ember.qr.QrAction.of(raw) }
    val Q = io.github.sirruf.ember.qr.QrAction
    val (kind, title, act) = when (a) {
        is io.github.sirruf.ember.qr.QrAction.Wifi -> Triple(t("qr.kind.wifi"), a.c.ssid, t("qr.act.wifi"))
        is io.github.sirruf.ember.qr.QrAction.MeshChannels -> Triple(t("qr.kind.mesh"),
            a.channels.joinToString(", ") { it.name }.ifBlank { t("camera.public") }, t("qr.act.mesh"))
        is io.github.sirruf.ember.qr.QrAction.Pair -> Triple(t("qr.kind.pair"), a.host, if (armed) t("qr.act.pair.again") else t("qr.act.pair"))
        is io.github.sirruf.ember.qr.QrAction.WebLogin -> Triple(t("weblogin.title"), a.base.substringAfter("://"), t("qr.act.open")) // opens by itself
        is io.github.sirruf.ember.qr.QrAction.Place -> Triple(t("qr.kind.place"), a.label.ifBlank { "%.5f, %.5f".format(java.util.Locale.US, a.lat, a.lon) }, t("qr.act.place"))
        is io.github.sirruf.ember.qr.QrAction.Contact -> Triple(t("qr.kind.contact"), listOf(a.name, a.phone).filter { it.isNotBlank() }.joinToString(" · "), t("qr.act.contact"))
        is io.github.sirruf.ember.qr.QrAction.Event -> {
            val whenText = java.time.Instant.ofEpochMilli(a.at).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", I18n.lang.locale))
            Triple(t("qr.kind.event"), "${a.title} · $whenText", if (armed) t("qr.act.event.again") else t("qr.act.event"))
        }
        is io.github.sirruf.ember.qr.QrAction.Link -> Triple(t("qr.kind.link"), a.raw.substringAfter("://").substringBefore('/'), t("qr.act.open"))
        is io.github.sirruf.ember.qr.QrAction.Text -> Triple(if (a.kind == "code") t("qr.kind.code") else t("qr.kind.text"), a.raw.take(120), t("qr.act.open"))
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 40.dp)
            .background(Os.Void.copy(alpha = .9f)).border(if (armed) 2.dp else 1.dp, Os.Signal).padding(12.dp)) {
            OsText("≡ $kind", OsType.Small, color = Os.Signal)
            OsText(title, OsType.Label, color = Os.Bone, lines = 2)
            OsText(act + " · " + t("qr.wheelHide"), OsType.Small, color = if (armed) Os.Signal else Os.Ash)
        }
    }
}

/** Canvas view «camera»: VISION // BACK, a SIGNAL frame with corner marks and a cross, the hint; a flash on each shot. */
@Composable
private fun CameraFrame(front: Boolean, forChat: Boolean, shots: Int, hint: Boolean = true) = OsScale {
    val flash = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(shots) { if (shots > 0) { flash.snapTo(.8f); flash.animateTo(0f, androidx.compose.animation.core.tween(300)) } }
    Box(Modifier.fillMaxSize()) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val m = 18.dp.toPx(); val top = 52.dp.toPx(); val bottom = size.height - 44.dp.toPx(); val l = 22.dp.toPx(); val w = 2.dp.toPx()
            val c = Os.Signal
            listOf(Offset(m, top) to Offset(1f, 1f), Offset(size.width - m, top) to Offset(-1f, 1f),
                Offset(m, bottom) to Offset(1f, -1f), Offset(size.width - m, bottom) to Offset(-1f, -1f)).forEach { (p, d) ->
                drawLine(c, p, Offset(p.x + l * d.x, p.y), w); drawLine(c, p, Offset(p.x, p.y + l * d.y), w)
            }
            val cx = size.width / 2; val cy = (top + bottom) / 2; val r = 14.dp.toPx()
            drawLine(c.copy(alpha = .8f), Offset(cx - r, cy), Offset(cx + r, cy), 1.dp.toPx())
            drawLine(c.copy(alpha = .8f), Offset(cx, cy - r), Offset(cx, cy + r), 1.dp.toPx())
            if (flash.value > 0f) drawRect(Os.Bone.copy(alpha = flash.value))
        }
        OsTitle(t("camera.title"), "// " + if (front) t("camera.front") else t("camera.back"),
            Modifier.padding(start = 18.dp, top = 16.dp).background(Os.Void.copy(alpha = .55f)).padding(horizontal = 4.dp), style = OsType.Title.copy(fontSize = 20.sp))
        if (hint) OsHint(if (forChat) t("camera.press_shoot_for_the")
            else t("camera.hint"),
            Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 18.dp, bottom = 14.dp).background(Os.Void.copy(alpha = .55f)))
    }
}
