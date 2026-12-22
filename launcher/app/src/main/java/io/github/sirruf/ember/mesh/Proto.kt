package io.github.sirruf.ember.mesh

import java.io.ByteArrayOutputStream

/**
 * A minimal protobuf reader and writer: enough for the Meshtastic messages EMBER uses (no generated code, no
 * library). Field numbers live in [MeshCodec], from the published Meshtastic protocol.
 */
class ProtoReader(private val b: ByteArray) {
    private var p = 0
    val done get() = p >= b.size

    /** Next field: (number, wire type); values are read with the matching function, or [skip]. */
    fun tag(): Pair<Int, Int> { val t = varint().toInt(); return (t ushr 3) to (t and 7) }

    fun varint(): Long {
        var r = 0L; var s = 0
        while (true) {
            val x = b[p++].toInt() and 0xFF
            r = r or ((x and 0x7F).toLong() shl s)
            if (x < 0x80) return r
            s += 7
        }
    }

    fun fixed32(): Long {
        val v = (b[p].toLong() and 0xFF) or ((b[p + 1].toLong() and 0xFF) shl 8) or ((b[p + 2].toLong() and 0xFF) shl 16) or ((b[p + 3].toLong() and 0xFF) shl 24)
        p += 4
        return v
    }

    fun float(): Float = java.lang.Float.intBitsToFloat(fixed32().toInt())
    fun bytes(): ByteArray { val n = varint().toInt(); val r = b.copyOfRange(p, p + n); p += n; return r }
    fun string(): String = String(bytes(), Charsets.UTF_8)

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> p += 8
            2 -> { val n = varint().toInt(); p += n } // not `p += varint()`: that reads p before varint moves it
            5 -> p += 4
            else -> throw IllegalArgumentException("wire type $wire")
        }
    }

    /** Reads every field, calling [f] with (number, wire type); [f] returns false for fields it did not read. */
    inline fun each(f: ProtoReader.(Int, Int) -> Boolean) {
        while (!done) { val (n, w) = tag(); if (!f(n, w)) skip(w) }
    }
}

class ProtoWriter {
    private val o = ByteArrayOutputStream()
    private fun raw(v: Long) { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { o.write(x.toInt()); return }; o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
    private fun tag(n: Int, w: Int) = raw(((n shl 3) or w).toLong())

    fun varint(n: Int, v: Long) = apply { if (v != 0L) { tag(n, 0); raw(v) } }
    fun bool(n: Int, v: Boolean) = varint(n, if (v) 1 else 0)
    fun fixed32(n: Int, v: Long) = apply {
        if (v != 0L) { tag(n, 5); for (i in 0 until 4) o.write(((v ushr (8 * i)) and 0xFF).toInt()) }
    }
    fun bytes(n: Int, v: ByteArray) = apply { tag(n, 2); raw(v.size.toLong()); o.write(v) }
    fun string(n: Int, v: String) = apply { if (v.isNotEmpty()) bytes(n, v.toByteArray(Charsets.UTF_8)) }
    fun message(n: Int, m: ProtoWriter) = bytes(n, m.toByteArray())
    fun toByteArray(): ByteArray = o.toByteArray()
}
