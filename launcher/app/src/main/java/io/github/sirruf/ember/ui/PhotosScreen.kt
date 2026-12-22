package io.github.sirruf.ember.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/** Where the camera keeps photos (on the device only), newest first. */
object Photos {
    fun dir(c: android.content.Context) = File(c.filesDir, "photos")
    fun list(c: android.content.Context): List<File> =
        dir(c).listFiles { f -> f.isFile && f.name.endsWith(".jpg") }?.sortedByDescending { it.lastModified() } ?: emptyList()
}

/**
 * Photos (deck row «Фото»): a grid of what the camera took. The wheel picks, the button opens a photo. In a photo
 * the wheel flips to the next one, the button opens its menu: back, ask the assistant, delete (a second press).
 * Back closes the photo, then the screen. Double press is the camera, as everywhere.
 */
@Composable
fun PhotosScreen(
    wheelIndex: Int, press: Int, viewing: Boolean, nudge: Int, flash: String?,
    onRows: (Int) -> Unit, onSelect: (Int) -> Unit, onView: (Boolean) -> Unit, onAsk: (String) -> Unit,
    menu: Boolean = false, photoAt: Int? = null, onMenuClosed: () -> Unit = {},
    onOpenPhoto: (Int) -> Unit = {}, onQrList: () -> Unit = {},
) = OsScale {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val photos = remember(version) { Photos.list(ctx) }
    // The list: «QR-коды» on top (once there are any), then the photos; rows by id, the press opens one.
    val scans = io.github.sirruf.ember.qr.QrHistory.flow(ctx).collectAsState().value.orEmpty()
    val off = if (scans.isNotEmpty()) 1 else 0
    if (!viewing) {
        val ids = (if (off == 1) listOf("qr") else emptyList()) + photos.map { "p:" + it.name }
        PageRows(ids, buildMap { put("qr", onQrList); photos.forEachIndexed { i, f -> put("p:" + f.name) { onOpenPhoto(i) } } },
            focus = ids.getOrNull(off) ?: ids.firstOrNull())
        if (LocalPage.current == null) LaunchedEffect(photos.size) { onRows(photos.size) }
    }
    // In the menu the wheel is the menu's: the photo's index waits in [photoAt].
    val sel = (if (menu) photoAt ?: 0 else wheelIndex).coerceIn(0, (photos.size - 1).coerceAtLeast(0))
    val row = if (LocalHeaderFocus.current) -1 else wheelIndex

    if (viewing && photos.isNotEmpty()) {
        Viewer(photos, sel, if (menu) wheelIndex else null, nudge, flash, onSelect, onClose = { onView(false) }, onAsk = onAsk,
            onDeleted = { version++ }, onMenuClosed = onMenuClosed)
        return@OsScale
    }
    if (viewing) LaunchedEffect(Unit) { onView(false) }
    val hint = if (photos.isEmpty()) t("photos.double_press_camera") else t("common.wheel_select_press_open")
    OsScreen(t("photos.photos"), "// ${photos.size}", hint, flash) {
        if (off == 1) OsRow(t("photos.qr"), selected = row == 0, value = "${scans.size} ›") { onQrList() }
        if (photos.isEmpty()) {
            OsText(t("photos.no_photos_double_press"),
                OsType.Body, Modifier.padding(top = 14.dp), color = Os.Ash, lines = 4)
            return@OsScreen
        }
        val grid = rememberLazyGridState()
        val photoSel = row - off
        LaunchedEffect(photoSel) { if (photoSel >= 0) grid.animateScrollToItem((photoSel - 3).coerceAtLeast(0)) }
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f).fillMaxWidth(), grid,
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(photos, key = { _, f -> f.path }) { i, f ->
                Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Os.Ember, ChamferShape())
                    .let { if (i == photoSel) it.border(2.dp, Os.Signal, ChamferShape()) else it }
                    .osTap { onOpenPhoto(i) }.padding(if (i == photoSel) 3.dp else 0.dp)) {
                    PhotoImage(f.path, 110, Modifier.fillMaxSize(), ContentScale.Crop)
                }
            }
        }
    }
}

@Composable
private fun Viewer(
    photos: List<File>, index: Int, menuAt: Int?, nudge: Int, flash: String?,
    onSelect: (Int) -> Unit, onClose: () -> Unit, onAsk: (String) -> Unit, onDeleted: () -> Unit, onMenuClosed: () -> Unit,
) {
    val f = photos[index.coerceIn(0, photos.size - 1)]
    val menu = menuAt != null
    var seenNudge by remember { mutableIntStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - seenNudge; seenNudge = nudge
        if (d != 0 && !menu) onSelect((index + d).coerceIn(0, photos.size - 1))
    }
    val taken = remember(f.path) { SimpleDateFormat("d MMM · HH:mm", I18n.lang.locale).format(Date(f.lastModified())).uppercase() }
    Box(Modifier.fillMaxSize().background(Os.Void)) {
        PhotoImage(f.path, 480, Modifier.fillMaxSize(), ContentScale.Fit)
        Row(Modifier.fillMaxWidth().background(Os.Void.copy(alpha = .7f)).padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            OsHeader(t("common.photo"), "// ${index + 1} / ${photos.size}", Modifier.weight(1f), style = OsType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp)))
            OsText(taken, OsType.Small, color = Os.Ash)
        }
        if (menu && flash == null) ActionMenuOver(listOf(
            MenuItem.Action(t("photos.ask_the_assistant"), "›", id = "ask") { onAsk(f.path) },
            MenuItem.Action(t("photo.delete"), "✕", id = "delete", confirm = t("delete.ask")) {
                f.delete()
                onDeleted()
                if (photos.size <= 1) { onMenuClosed(); onClose() } else onMenuClosed()
            },
        ), menuAt ?: 0, Modifier.align(Alignment.BottomCenter))
        else Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Os.Void.copy(alpha = .8f)).padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 14.dp)) {
            if (flash != null) OsFlash(flash) else OsHint(t("photo.hint"))
        }
    }
}

/** A photo from the R1's own storage, decoded about [size] canvas px on its short side, turned by its EXIF. */
@Composable
internal fun PhotoImage(path: String, size: Int, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    val px = with(LocalDensity.current) { size.dp.roundToPx() }
    val bmp by produceState<ImageBitmap?>(null, path, px) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(path, o)
                var sample = 1
                while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= px) sample *= 2
                val b = android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })!!
                val rot = when (android.media.ExifInterface(path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
                (if (rot == 0f) b else android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(rot) }, true)).asImageBitmap()
            }.getOrNull()
        }
    }
    bmp?.let { Image(it, null, modifier, contentScale = scale) }
}
