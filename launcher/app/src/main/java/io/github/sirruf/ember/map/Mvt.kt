package io.github.sirruf.ember.map

/**
 * Mapbox Vector Tiles (OpenMapTiles schema, slimmed by our server: server/r1server/tiles.py), decoded into
 * what the map draws. Geometry is kept in tile units (0..[MvtTile.extent]); no Android here, so it is tested on the JVM.
 */
class MvtFeature(
    val layer: String,
    /** 1 point, 2 line, 3 polygon. */
    val type: Int,
    val tags: Map<String, Any>,
    /** Each part: x0,y0,x1,y1… Polygons: rings (outer and holes, drawn even-odd). */
    val parts: List<FloatArray>,
) {
    val cls: String get() = tags["class"] as? String ?: ""
    val name: String? get() = (tags["name"] as? String)?.takeIf { it.isNotBlank() }
    fun int(key: String): Int? = (tags[key] as? Number)?.toInt()
}

class MvtTile(val features: List<MvtFeature>, val extent: Int = 4096) {
    fun layer(name: String) = features.filter { it.layer == name }
}

object Mvt {
    fun decode(b: ByteArray): MvtTile {
        val out = ArrayList<MvtFeature>()
        var extent = 4096
        val r = Pb(b, 0, b.size)
        while (r.more()) {
            val (f, w) = r.key()
            if (f == 3 && w == 2) { val (s, e) = r.bytes(); extent = layer(b, s, e, out) } else r.skip(w)
        }
        return MvtTile(out, extent)
    }

    private fun layer(b: ByteArray, start: Int, end: Int, out: MutableList<MvtFeature>): Int {
        var name = ""
        val keys = ArrayList<String>()
        val values = ArrayList<Any>()
        val feats = ArrayList<IntArray>() // start, end
        var extent = 4096
        val r = Pb(b, start, end)
        while (r.more()) {
            val (f, w) = r.key()
            when {
                f == 1 && w == 2 -> name = r.string()
                f == 3 && w == 2 -> keys += r.string()
                f == 4 && w == 2 -> { val (s, e) = r.bytes(); values += value(b, s, e) }
                f == 2 && w == 2 -> { val (s, e) = r.bytes(); feats += intArrayOf(s, e) }
                f == 5 && w == 0 -> extent = r.varint().toInt()
                else -> r.skip(w)
            }
        }
        for ((s, e) in feats.map { it[0] to it[1] }) {
            var type = 0
            var tags: Map<String, Any> = emptyMap()
            var geom: IntArray? = null
            val fr = Pb(b, s, e)
            while (fr.more()) {
                val (f, w) = fr.key()
                when {
                    f == 2 && w == 2 -> {
                        val t = fr.packed()
                        val m = HashMap<String, Any>(t.size / 2)
                        var i = 0
                        while (i + 1 < t.size) { keys.getOrNull(t[i])?.let { k -> values.getOrNull(t[i + 1])?.let { m[k] = it } }; i += 2 }
                        tags = m
                    }
                    f == 3 && w == 0 -> type = fr.varint().toInt()
                    f == 4 && w == 2 -> geom = fr.packed()
                    else -> fr.skip(w)
                }
            }
            val g = geom ?: continue
            if (type !in 1..3) continue
            out += MvtFeature(name, type, tags, geometry(g, type))
        }
        return extent
    }

    private fun value(b: ByteArray, s: Int, e: Int): Any {
        val r = Pb(b, s, e)
        var v: Any = ""
        while (r.more()) {
            val (f, w) = r.key()
            v = when {
                f == 1 && w == 2 -> r.string()
                f == 2 && w == 5 -> java.lang.Float.intBitsToFloat(r.fixed32())
                f == 3 && w == 1 -> java.lang.Double.longBitsToDouble(r.fixed64())
                (f == 4 || f == 5) && w == 0 -> r.varint()
                f == 6 && w == 0 -> r.varint().let { (it ushr 1) xor -(it and 1) }
                f == 7 && w == 0 -> r.varint() != 0L
                else -> { r.skip(w); v }
            }
        }
        return v
    }

    /** Commands: MoveTo 1, LineTo 2, ClosePath 7; coordinates are zigzag deltas. */
    internal fun geometry(g: IntArray, type: Int): List<FloatArray> {
        val parts = ArrayList<FloatArray>()
        var cur = FloatArrayBuilder()
        var x = 0; var y = 0; var i = 0
        while (i < g.size) {
            val cmd = g[i] and 7; val count = g[i] ushr 3; i++
            when (cmd) {
                1, 2 -> repeat(count) {
                    if (i + 1 >= g.size) return parts.also { if (cur.size > 0) parts += cur.done() }
                    x += zz(g[i]); y += zz(g[i + 1]); i += 2
                    if (cmd == 1 && type != 1 && cur.size > 0) { parts += cur.done(); cur = FloatArrayBuilder() }
                    cur.add(x.toFloat(), y.toFloat())
                }
                7 -> if (cur.size >= 2) cur.add(cur[0], cur[1])
                else -> return parts
            }
        }
        if (cur.size > 0) parts += cur.done()
        return parts
    }

    private fun zz(n: Int) = (n ushr 1) xor -(n and 1)
}

internal class FloatArrayBuilder {
    private var a = FloatArray(16)
    var size = 0; private set
    operator fun get(i: Int) = a[i]
    fun add(x: Float, y: Float) {
        if (size + 2 > a.size) a = a.copyOf(a.size * 2)
        a[size++] = x; a[size++] = y
    }
    fun done(): FloatArray = a.copyOf(size)
}

/** A protobuf reader over [b] from [pos] to [end]. */
internal class Pb(private val b: ByteArray, var pos: Int, private val end: Int) {
    fun more() = pos < end
    fun varint(): Long {
        var r = 0L; var s = 0
        while (true) {
            val c = b[pos++].toInt() and 0xFF
            r = r or ((c and 0x7F).toLong() shl s); s += 7
            if (c < 0x80) return r
        }
    }
    fun key(): Pair<Int, Int> { val k = varint().toInt(); return (k ushr 3) to (k and 7) }
    fun bytes(): Pair<Int, Int> { val n = varint().toInt(); val s = pos; pos += n; return s to pos }
    fun string(): String { val (s, e) = bytes(); return String(b, s, e - s, Charsets.UTF_8) }
    fun fixed32(): Int { var v = 0; for (i in 0 until 4) v = v or ((b[pos + i].toInt() and 0xFF) shl (8 * i)); pos += 4; return v }
    fun fixed64(): Long { var v = 0L; for (i in 0 until 8) v = v or ((b[pos + i].toLong() and 0xFF) shl (8 * i)); pos += 8; return v }
    fun packed(): IntArray {
        val (s, e) = bytes()
        val r = Pb(b, s, e)
        val out = ArrayList<Int>()
        while (r.more()) out += r.varint().toInt()
        return out.toIntArray()
    }
    fun skip(w: Int) {
        when (w) { 0 -> varint(); 1 -> pos += 8; 2 -> bytes(); 5 -> pos += 4; else -> throw IllegalStateException("wire $w") }
    }
}
