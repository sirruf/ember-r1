package io.github.sirruf.ember.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.map.MapTiles
import io.github.sirruf.ember.map.Merc
import io.github.sirruf.ember.map.MvtFeature
import io.github.sirruf.ember.map.MvtTile
import io.github.sirruf.ember.map.TileKey
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/** A point the assistant (map_show) or the user put on the map. */
data class MapPin(val lat: Double, val lon: Double, val label: String)

/** A route from our server (OSRM): [points] lat,lon,lat,lon…; [steps] — spoken by the assistant. */
class MapRoute(val points: DoubleArray, val distanceM: Int, val durationS: Int, val mode: String, val steps: List<String>)

/** Someone on the map: a MESH node with a position. */
data class MapMark(val lat: Double, val lon: Double, val label: String)

private const val MIN_ZOOM = 2.0
private const val MAX_ZOOM = 18.0
private const val DATA_MAX = 14

/**
 * The map (canvas «map»): OpenStreetMap vector tiles through our server, drawn in EMBER colours — amber roads on
 * black, water and parks as dim fills, names in our fonts. Wheel — zoom, finger — move, press — to me (GPS).
 * Nothing moves by itself: the screen redraws only when tiles arrive or the view changes.
 */
@Composable
fun MapScreen(
    pins: List<MapPin>, route: MapRoute?, marks: List<MapMark>, saved: List<MapMark>, nudge: Int, press: Int, flash: String?, lang: String,
    lastFix: suspend () -> android.location.Location?, freshFix: suspend () -> android.location.Location?, onNote: (String) -> Unit,
) = OsScale {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("r1-map", android.content.Context.MODE_PRIVATE) }
    var lat by remember { mutableDoubleStateOf(prefs.getFloat("lat", 50f).toDouble()) }
    var lon by remember { mutableDoubleStateOf(prefs.getFloat("lon", 20f).toDouble()) }
    var zoom by remember { mutableDoubleStateOf(prefs.getFloat("zoom", 3f).toDouble()) }
    var me by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var meAcc by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()
    val version by MapTiles.version.collectAsState()
    val offline by MapTiles.offline.collectAsState()

    fun save() = prefs.edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).putFloat("zoom", zoom.toFloat()).apply()

    // Open: what the assistant gave (points, a route), else where I was last seen (no GPS warm-up for that), else the last view.
    var size by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    LaunchedEffect(pins, route, size) {
        if (size == androidx.compose.ui.geometry.Size.Zero) return@LaunchedEffect
        val l = lastFix()
        if (l != null) { me = l.latitude to l.longitude; meAcc = l.accuracy }
        // Fit what was asked for: the points, the route, and me when I am on the route.
        val pts = ArrayList<Pair<Double, Double>>()
        pins.forEach { pts += it.lat to it.lon }
        route?.let { r -> var i = 0; while (i + 1 < r.points.size) { pts += r.points[i] to r.points[i + 1]; i += 2 } }
        if (pts.isNotEmpty()) {
            fitView(pts, size.width.toDouble(), size.height.toDouble(), k = context.resources.displayMetrics.density)
                .let { (la, lo, z) -> lat = la; lon = lo; zoom = z }
            save()
        } else if (l != null && !prefs.contains("lat")) { lat = l.latitude; lon = l.longitude; zoom = 15.0; save() }
    }
    var lastNudge by remember { mutableIntStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - lastNudge; lastNudge = nudge
        if (d != 0) { zoom = (zoom + d * 0.5).coerceIn(MIN_ZOOM, MAX_ZOOM); save() }
    }
    var lastPress by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) {
        if (press == lastPress) return@LaunchedEffect
        lastPress = press
        onNote(t("map.getting_gps"))
        val l = freshFix()
        if (l == null) onNote(t("common.no_gps_fix_go"))
        else { me = l.latitude to l.longitude; meAcc = l.accuracy; lat = l.latitude; lon = l.longitude; zoom = zoom.coerceAtLeast(15.0); save() }
    }

    val k = context.resources.displayMetrics.density
    val ink = remember { Ink(context, k) }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { size = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                // The side edges and the bottom edge are the root's: back either way, and up to the apps.
                if (down.position.x < 28.dp.toPx() || down.position.x > size.width - 28.dp.toPx() || down.position.y > size.height - 36.dp.toPx()) return@awaitEachGesture
                SliderDrag.active = true
                down.consume()
                var prev = down.position
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    val d = ch.position - prev; prev = ch.position
                    ch.consume()
                    val z = zoom
                    val x = Merc.x(lon, z) - d.x; val y = Merc.y(lat, z) - d.y
                    lon = ((Merc.lon(x, z) + 540.0) % 360.0) - 180.0
                    lat = Merc.lat(y, z).coerceIn(-Merc.MAX_LAT, Merc.MAX_LAT)
                }
                SliderDrag.active = false
                save()
            }
        }) {
            version.let { } // redraw when tiles arrive
            val w = size.width; val h = size.height
            val c = drawContext.canvas.nativeCanvas
            c.drawColor(Os.Void.toArgb())
            val dz = zoom.roundToInt().coerceIn(0, DATA_MAX)
            val scale = 2.0.pow(zoom - dz)
            val cx = Merc.x(lon, dz.toDouble()); val cy = Merc.y(lat, dz.toDouble())
            val n = 1 shl dz
            val x0 = floor((cx - w / 2 / scale) / Merc.TILE).toInt(); val x1 = floor((cx + w / 2 / scale) / Merc.TILE).toInt()
            val y0 = floor((cy - h / 2 / scale) / Merc.TILE).toInt().coerceAtLeast(0); val y1 = floor((cy + h / 2 / scale) / Merc.TILE).toInt().coerceAtMost(n - 1)
            val ts = (Merc.TILE * scale).toFloat()
            val wanted = ArrayList<TileKey>()
            val shown = ArrayList<Triple<MvtTile, RectF, Float>>() // tile, its screen rect, its own scale
            for (ty in y0..y1) for (tx in x0..x1) {
                val key = TileKey(dz, ((tx % n) + n) % n, ty)
                val left = ((tx * Merc.TILE - cx) * scale + w / 2).toFloat(); val top = ((ty * Merc.TILE - cy) * scale + h / 2).toFloat()
                val rect = RectF(left, top, left + ts, top + ts)
                val t = MapTiles.get(key, lang)
                if (t != null) { shown += Triple(t, rect, ts); continue }
                wanted += key
                // Meanwhile a parent from memory, cut to this square: zooming never goes black.
                for (up in 1..4) {
                    if (dz - up < 0) break
                    val p = MapTiles.get(TileKey(dz - up, key.x shr up, key.y shr up), lang) ?: continue
                    val big = ts * (1 shl up)
                    val pl = left - (key.x and ((1 shl up) - 1)) * ts; val pt = top - (key.y and ((1 shl up) - 1)) * ts
                    c.save(); c.clipRect(rect)
                    ink.tile(c, p, RectF(pl, pt, pl + big, pt + big), big, zoom)
                    c.restore()
                    break
                }
            }
            // The centre first: it is what the eye is on.
            MapTiles.want(wanted.sortedBy { (it.x - cx / Merc.TILE).let { d -> d * d } + (it.y - cy / Merc.TILE).let { d -> d * d } }, lang)
            shown.forEach { (t, r, s) -> c.save(); c.clipRect(r); ink.tile(c, t, r, s, zoom); c.restore() }
            // Labels last, over every tile, without overlaps.
            val taken = arrayListOf(RectF(0f, 0f, w, 58 * k), RectF(0f, h - 70 * k, w, h)) // title; scale, © and hint
            val named = HashSet<String>()
            fun px(la: Double, lo: Double): Pair<Float, Float> {
                var dx = Merc.x(lo, dz.toDouble()) - cx
                val world = Merc.TILE * n
                if (dx > world / 2) dx -= world else if (dx < -world / 2) dx += world
                return (dx * scale + w / 2).toFloat() to ((Merc.y(la, dz.toDouble()) - cy) * scale + h / 2).toFloat()
            }
            // The route under «me»: its light line must not cover where I am.
            route?.let { r ->
                val line = Path(); var i = 0
                while (i + 1 < r.points.size) { val (x, y) = px(r.points[i], r.points[i + 1]); if (i == 0) line.moveTo(x, y) else line.lineTo(x, y); i += 2 }
                ink.route(c, line)
            }
            me?.let { (la, lo) ->
                val (x, y) = px(la, lo)
                val r = (meAcc / Merc.metresPerPx(la, zoom)).toFloat().coerceIn(6 * k, w)
                ink.me(c, x, y, r); taken += RectF(x - 8 * k, y - 8 * k, x + 8 * k, y + 8 * k)
            }
            marks.forEach { m -> val (x, y) = px(m.lat, m.lon); if (y > 58 * k && y < h - 70 * k) ink.mark(c, x, y, m.label, taken) }
            // Saved places (place_save): always there; one under a pin shows only the pin.
            saved.forEach { m -> if (pins.none { kotlin.math.abs(it.lat - m.lat) < 1e-5 && kotlin.math.abs(it.lon - m.lon) < 1e-5 }) {
                val (x, y) = px(m.lat, m.lon); if (y > 58 * k && y < h - 70 * k) ink.saved(c, x, y, m.label, taken) } }
            pins.forEachIndexed { i, p -> val (x, y) = px(p.lat, p.lon)
                ink.pin(c, x, y, if (pins.size > 1) "${i + 1} " + p.label else p.label, taken) }
            shown.forEach { (t, r, s) -> ink.labels(c, t, r, s, zoom, taken, named, w, h) }
            ink.scaleBar(c, lat, zoom, h)
        }
        OsTitle(t("map.map"), route?.let { routeSummary(it) } ?: ("z${zoom.roundToInt()}" + if (offline) t("map.offline") else ""),
            Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 16.dp))
        OsText("© OpenStreetMap", OsType.Hint, Modifier.align(Alignment.BottomStart).padding(start = 18.dp, bottom = 14.dp), color = Os.Ash2)
        OsHint(t("map.wheel_zoom_press_me"),
            Modifier.align(Alignment.BottomEnd).padding(start = 120.dp, end = 26.dp, bottom = 14.dp))
        if (flash != null) OsFlash(flash, Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 52.dp))
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { SliderDrag.active = false } }
}

/** «ПЕШКОМ 1.1 KM · 15 МИН». */
internal fun routeSummary(r: MapRoute): String {
    val how = when (r.mode) { "car" -> t("map.car"); "bike" -> t("map.bike"); else -> t("map.walk") }
    val d = if (r.distanceM < 1000) "${r.distanceM} M" else "%.1f KM".format(java.util.Locale.ROOT, r.distanceM / 1000.0)
    val min = (r.durationS + 59) / 60
    return "$how $d · " + if (min < 60) t("map.min", "min" to min) else t("map.h_min", "h" to min / 60, "m" to min % 60)
}

/** Centre and zoom that hold all [pts] on a [w]×[h] screen, clear of the header and footer. */
internal fun fitView(pts: List<Pair<Double, Double>>, w: Double, h: Double, k: Float): Triple<Double, Double, Double> {
    val xs = pts.map { Merc.x(it.second, 0.0) }; val ys = pts.map { Merc.y(it.first, 0.0) }
    val cx = (xs.min() + xs.max()) / 2; val cy = (ys.min() + ys.max()) / 2
    val dx = (xs.max() - xs.min()).coerceAtLeast(1e-9); val dy = (ys.max() - ys.min()).coerceAtLeast(1e-9)
    val z = minOf(Math.log((w - 60 * k) / dx) / Math.log(2.0), Math.log((h - 150 * k) / dy) / Math.log(2.0)).coerceIn(MIN_ZOOM, 16.5)
    // a little lower down: the header takes more than the footer
    return Triple(Merc.lat(cy, 0.0), Merc.lon(cx, 0.0), floor(z * 2) / 2)
}

/** The EMBER map style: paints and the drawing of one tile, its labels and the marks. */
private class Ink(context: android.content.Context, private val k: Float) {
    private val mono = androidx.core.content.res.ResourcesCompat.getFont(context, io.github.sirruf.ember.R.font.jetbrains_mono_400)
    private val tektur = androidx.core.content.res.ResourcesCompat.getFont(context, io.github.sirruf.ember.R.font.tektur_600)
    private fun fill(c: Long) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.toInt(); style = Paint.Style.FILL }
    private fun line(c: Long, dash: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        if (dash) pathEffect = android.graphics.DashPathEffect(floatArrayOf(3f, 3f), 0f)
    }
    private val wood = fill(0xFF0E0906); private val grass = fill(0xFF120B07); private val water = fill(0xFF2A1810)
    private val building = fill(0xFF1A110C); private val shore = line(0xFF5A2A16)
    private val major = line(0xFFFF5A1F); private val primary = line(0xFFD9541F); private val secondary = line(0xFFA07A66)
    private val minor = line(0xFF5A2A16); private val path = line(0xFF5A2A16, dash = true); private val rail = line(0xFF5A4034, dash = true)
    private val river = line(0xFF3A2216); private val border = line(0xFF5A4034, dash = true)
    private fun text(face: android.graphics.Typeface?, c: Long, sp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; color = c.toInt(); textSize = sp * k }
    private val city = text(tektur, 0xFFF3E9DF, 13f); private val town = text(tektur, 0xFFCDBFB3, 11f)
    private val street = text(mono, 0xFFCDBFB3, 9f); private val poi = text(mono, 0xFFA07A66, 9f); private val waterText = text(mono, 0xFF7A5A48, 9f)
    private val markText = text(tektur, 0xFFF3E9DF, 11f); private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF050403.toInt(); style = Paint.Style.FILL }
    private val signal = fill(0xFFFF5A1F); private val signalLine = line(0xFFFF5A1F); private val bone = fill(0xFFF3E9DF)

    /** Paths per tile and layer style, in tile units: built once, scaled at draw time. */
    private val cache = WeakHashMap<MvtTile, List<Pair<Paint, Path>>>()

    private fun roadPaint(f: MvtFeature): Paint? = when (f.cls) {
        "motorway", "trunk" -> major
        "primary" -> primary
        "secondary", "tertiary" -> secondary
        "minor", "service", "raceway", "busway" -> minor
        "path", "track", "bridleway", "pier" -> path
        "rail", "transit" -> rail
        "ferry" -> path
        else -> null
    }

    private fun paths(t: MvtTile): List<Pair<Paint, Path>> = cache.getOrPut(t) {
        val by = LinkedHashMap<Paint, Path>()
        fun add(p: Paint, f: MvtFeature) {
            val path = by.getOrPut(p) { Path().apply { fillType = Path.FillType.EVEN_ODD } }
            for (part in f.parts) {
                if (part.size < 4) continue
                path.moveTo(part[0], part[1])
                var i = 2
                while (i + 1 < part.size) { path.lineTo(part[i], part[i + 1]); i += 2 }
                if (f.type == 3) path.close()
            }
        }
        // Order is the stacking: ground, water, buildings, borders, then roads from small to big.
        for (f in t.features) when (f.layer) {
            "landcover" -> if (f.cls in setOf("wood", "forest")) add(wood, f) else if (f.cls in setOf("grass", "wetland", "farmland")) add(grass, f)
            "park" -> add(grass, f)
        }
        for (f in t.features) when (f.layer) { "water" -> { add(water, f); add(shore, f) }; "waterway" -> add(river, f) }
        for (f in t.features) if (f.layer == "building") add(building, f)
        for (f in t.features) if (f.layer == "boundary" && (f.int("admin_level") ?: 9) <= 4 && f.int("maritime") != 1) add(border, f)
        for (p in listOf(rail, path, minor, secondary, primary, major))
            for (f in t.features) if (f.layer == "transportation" && f.type == 2 && roadPaint(f) == p) add(p, f)
        by.toList()
    }

    /** Line widths in screen pixels, by zoom. */
    private fun width(p: Paint, zoom: Double): Float {
        val z = ((zoom - 10) / 6).coerceIn(0.0, 1.0).toFloat()
        return k * when (p) {
            major -> 1f + 1.6f * z
            primary -> 0.9f + 1.4f * z
            secondary -> 0.7f + 1.2f * z
            minor -> if (zoom < 13) 0f else 0.4f + 1.1f * z
            path, rail -> if (zoom < 14) 0f else 0.8f
            river -> 0.8f + z
            border -> 1f
            shore -> 0.6f
            else -> 1f
        }
    }

    fun tile(c: android.graphics.Canvas, t: MvtTile, r: RectF, size: Float, zoom: Double) {
        val s = size / t.extent
        c.save(); c.translate(r.left, r.top); c.scale(s, s)
        for ((p, path) in paths(t)) {
            if (p === building && zoom < 15) continue
            if (p.style == Paint.Style.STROKE) {
                val wpx = width(p, zoom)
                if (wpx <= 0f) continue
                p.strokeWidth = wpx / s
                (p.pathEffect as? android.graphics.DashPathEffect)?.let { p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(3 * k / s, 3 * k / s), 0f) }
            }
            c.drawPath(path, p)
        }
        c.restore()
    }

    private fun place(c: android.graphics.Canvas, text: String, x: Float, y: Float, paint: Paint, taken: MutableList<RectF>, w: Float = Float.MAX_VALUE, h: Float = Float.MAX_VALUE): Boolean {
        val tw = paint.measureText(text)
        val box = RectF(x - tw / 2 - 2 * k, y - paint.textSize, x + tw / 2 + 2 * k, y + paint.textSize * 0.3f)
        if (box.left < 0 || box.right > w || box.top < 0 || box.bottom > h) return false
        if (taken.any { RectF.intersects(it, box) }) return false
        taken += box
        c.drawRect(box, halo)
        c.drawText(text, x - tw / 2, y, paint)
        return true
    }

    fun labels(c: android.graphics.Canvas, t: MvtTile, r: RectF, size: Float, zoom: Double, taken: MutableList<RectF>, named: MutableSet<String>, w: Float, h: Float) {
        val s = size / t.extent
        fun at(part: FloatArray, i: Int) = (r.left + part[i] * s) to (r.top + part[i + 1] * s)
        val places = t.layer("place").sortedBy { it.int("rank") ?: 99 }
        for (f in places) {
            val name = f.name ?: continue
            val paint = when (f.cls) {
                "city", "country", "state" -> city
                "town" -> if (zoom >= 8) city else continue
                "village", "suburb" -> if (zoom >= 12) town else continue
                "hamlet", "neighbourhood", "quarter", "isolated_dwelling" -> if (zoom >= 14) town else continue
                else -> continue
            }
            val p = f.parts.firstOrNull() ?: continue
            if (name in named) continue
            val (x, y) = at(p, 0)
            if (place(c, name.uppercase(), x, y, paint, taken, w, h)) named += name
        }
        if (zoom >= 13) for (f in t.layer("water_name")) { val n = f.name ?: continue; val p = f.parts.firstOrNull() ?: continue; val (x, y) = at(p, 0); place(c, n, x, y, waterText, taken, w, h) }
        if (zoom >= 15) {
            for (f in t.layer("transportation_name")) {
                val name = f.name ?: continue
                if (name in named) continue
                val p = f.parts.maxByOrNull { it.size } ?: continue
                if (p.size < 4) continue
                val mid = (p.size / 4) * 2
                val (x, y) = at(p, mid)
                if (place(c, name, x, y, street, taken, w, h)) named += name
            }
        }
        if (zoom >= 16) for (f in t.layer("poi").sortedBy { it.int("rank") ?: 99 }) {
            val n = f.name ?: continue; val p = f.parts.firstOrNull() ?: continue; val (x, y) = at(p, 0)
            if (place(c, "· $n", x, y, poi, taken, w, h)) Unit
        }
    }

    /**
     * The route glows: a BONE core no road has, soft SIGNAL light around it (thin layers adding up towards the core, no
     * visible rings), on a dark bed that dims the road underneath and fades out too. Main roads are SIGNAL lines
     * themselves, so a SIGNAL route was lost among them.
     */
    private val routeLayers = (listOf(20f, 16f, 12f).map { 0x48050403L to it } +
        listOf(18f to 0x0EL, 15.5f to 0x12L, 13f to 0x18L, 10.5f to 0x20L, 8.5f to 0x2CL, 6.5f to 0x40L).map { (w, a) -> ((a shl 24) or 0xFF5A1FL) to w } +
        (0xFFF3E9DFL to 2.6f)).map { (color, w) -> line(color).apply { strokeWidth = w * k } }
    fun route(c: android.graphics.Canvas, p: Path) = routeLayers.forEach { c.drawPath(p, it) }

    fun me(c: android.graphics.Canvas, x: Float, y: Float, acc: Float) {
        signalLine.strokeWidth = 1 * k; signalLine.pathEffect = null
        signalLine.alpha = 90; c.drawCircle(x, y, acc, signalLine); signalLine.alpha = 255
        c.drawCircle(x, y, 5 * k, halo); c.drawCircle(x, y, 3.5f * k, signal)
    }

    fun mark(c: android.graphics.Canvas, x: Float, y: Float, label: String, taken: MutableList<RectF>) {
        val p = Path().apply { moveTo(x, y - 5 * k); lineTo(x + 5 * k, y); lineTo(x, y + 5 * k); lineTo(x - 5 * k, y); close() }
        c.drawPath(p, bone)
        place(c, label, x, y - 8 * k, markText, taken)
    }

    /** A saved place: a SIGNAL-framed square, its name in BONE. */
    fun saved(c: android.graphics.Canvas, x: Float, y: Float, label: String, taken: MutableList<RectF>) {
        signalLine.strokeWidth = 1.5f * k; signalLine.pathEffect = null; signalLine.alpha = 255
        c.drawRect(x - 5 * k, y - 5 * k, x + 5 * k, y + 5 * k, halo); c.drawRect(x - 4 * k, y - 4 * k, x + 4 * k, y + 4 * k, signalLine)
        c.drawRect(x - 1.5f * k, y - 1.5f * k, x + 1.5f * k, y + 1.5f * k, bone)
        place(c, label.uppercase(), x, y - 9 * k, markText, taken)
    }

    fun pin(c: android.graphics.Canvas, x: Float, y: Float, label: String, taken: MutableList<RectF>) {
        val p = Path().apply { moveTo(x, y); lineTo(x - 6 * k, y - 12 * k); lineTo(x + 6 * k, y - 12 * k); close() }
        c.drawPath(p, signal)
        if (label.isNotBlank()) place(c, label.uppercase().take(30), x, y - 16 * k, markText, taken)
    }

    fun scaleBar(c: android.graphics.Canvas, lat: Double, zoom: Double, h: Float) {
        val mpp = Merc.metresPerPx(lat, zoom)
        val target = 70 * k * mpp
        val nice = listOf(5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0, 50_000.0, 100_000.0, 200_000.0, 500_000.0, 1_000_000.0)
            .lastOrNull { it <= target } ?: 5.0
        val len = (nice / mpp).toFloat()
        val x = 18 * k; val y = h - 36 * k
        secondary.strokeWidth = 1.5f * k
        c.drawLine(x, y, x + len, y, secondary); c.drawLine(x, y - 4 * k, x, y, secondary); c.drawLine(x + len, y - 4 * k, x + len, y, secondary)
        c.drawText(if (nice >= 1000) "${(nice / 1000).toInt()} km" else "${nice.toInt()} m", x + len + 4 * k, y + 3 * k, poi)
    }
}
