package io.github.sirruf.ember.accessory

import java.io.ByteArrayOutputStream

/**
 * The Flipper Zero RPC wire format, written here from the published message layout (field numbers only; no
 * Flipper code is used): each message is a protobuf `Main` (command_id 1, command_status 2, has_next 3, one
 * content field) behind a varint length. Only what EMBER asks for is here.
 */
object FlipperCodec {
    // Main content fields.
    const val PING_REQ = 5; const val PING_RESP = 6
    const val STORAGE_INFO_REQ = 28; const val STORAGE_INFO_RESP = 29
    const val DEVICE_INFO_REQ = 32; const val DEVICE_INFO_RESP = 33
    const val POWER_INFO_REQ = 44; const val POWER_INFO_RESP = 45
    const val APP_START_REQ = 16
    const val SCREEN_START_REQ = 20; const val SCREEN_STOP_REQ = 21; const val SCREEN_FRAME = 22
    const val INPUT_REQ = 23
    const val STORAGE_LIST_REQ = 7; const val STORAGE_READ_REQ = 9
    const val STORAGE_WRITE_REQ = 11; const val STORAGE_MKDIR_REQ = 13; const val STORAGE_MD5_REQ = 14; const val STORAGE_MD5_RESP = 15
    const val APP_EXIT_REQ = 47; const val APP_STATE = 58; const val APP_DATA = 65
    /** command_status: another app holds the Flipper. */
    const val ERROR_APP_LOCKED = 17
    const val EMPTY = 4

    enum class Key { UP, DOWN, RIGHT, LEFT, OK, BACK }
    enum class Press { PRESS, RELEASE, SHORT, LONG, REPEAT }

    class W {
        val out = ByteArrayOutputStream()
        fun varint(v: Long): W { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return this }; out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
        fun uint(f: Int, v: Long): W = if (v == 0L) this else varint((f shl 3).toLong()).varint(v)
        fun bytes(f: Int, b: ByteArray): W { varint(((f shl 3) or 2).toLong()).varint(b.size.toLong()); out.write(b); return this }
        fun str(f: Int, s: String): W = if (s.isEmpty()) this else bytes(f, s.toByteArray())
        fun done(): ByteArray = out.toByteArray()
    }

    /** One framed request: varint length + Main. */
    fun request(id: Int, field: Int, body: ByteArray = ByteArray(0), hasNext: Boolean = false): ByteArray {
        val main = W().uint(1, id.toLong()).uint(3, if (hasNext) 1 else 0).bytes(field, body).done()
        return W().varint(main.size.toLong()).also { it.out.write(main) }.done()
    }

    fun input(key: Key, type: Press): ByteArray = W().uint(1, key.ordinal.toLong()).uint(2, type.ordinal.toLong()).done()
    fun path(p: String): ByteArray = W().str(1, p).done()
    fun appStart(name: String, args: String = ""): ByteArray = W().str(1, name).str(2, args).done()
    /** A piece of a file write: path + File{data}. */
    fun writePart(path: String, data: ByteArray): ByteArray = W().str(1, path).bytes(2, W().bytes(4, data).done()).done()
    fun data(b: ByteArray): ByteArray = W().bytes(1, b).done()

    data class Msg(val id: Int, val status: Int, val hasNext: Boolean, val field: Int, val body: ByteArray)

    /** Field number → values (Long for varints, ByteArray for length-delimited). Unknown wire types end the read. */
    fun fields(b: ByteArray): Map<Int, List<Any>> {
        val m = LinkedHashMap<Int, MutableList<Any>>()
        var i = 0
        fun vr(): Long { var r = 0L; var s = 0; while (i < b.size) { val c = b[i++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl s); if (c < 0x80) break; s += 7 }; return r }
        while (i < b.size) {
            val tag = vr(); val f = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> m.getOrPut(f) { mutableListOf() }.add(vr())
                2 -> { val n = vr().toInt(); if (n < 0 || i + n > b.size) break; m.getOrPut(f) { mutableListOf() }.add(b.copyOfRange(i, i + n)); i += n }
                1 -> i += 8
                5 -> i += 4
                else -> break
            }
        }
        return m
    }

    fun parse(b: ByteArray): Msg {
        val f = fields(b)
        val content = f.keys.firstOrNull { it > 3 } ?: EMPTY
        return Msg((f[1]?.firstOrNull() as? Long)?.toInt() ?: 0, (f[2]?.firstOrNull() as? Long)?.toInt() ?: 0,
            (f[3]?.firstOrNull() as? Long) == 1L, content, f[content]?.firstOrNull() as? ByteArray ?: ByteArray(0))
    }

    fun str(body: ByteArray, f: Int): String = (fields(body)[f]?.firstOrNull() as? ByteArray)?.toString(Charsets.UTF_8) ?: ""
    fun num(body: ByteArray, f: Int): Long = fields(body)[f]?.firstOrNull() as? Long ?: 0L

    /** Gathers notification chunks into whole messages (each behind its varint length). */
    class Framer {
        private var buf = ByteArray(0)
        fun feed(chunk: ByteArray): List<ByteArray> {
            buf += chunk
            val out = mutableListOf<ByteArray>()
            while (true) {
                var i = 0; var n = 0L; var s = 0; var whole = false
                while (i < buf.size && i < 5) { val c = buf[i++].toInt() and 0xFF; n = n or ((c and 0x7F).toLong() shl s); if (c < 0x80) { whole = true; break }; s += 7 }
                // No message of ours is this long: we are out of step with the stream, step a byte and look again.
                if ((whole && n > MAX_FRAME) || (!whole && i >= 5)) { buf = buf.copyOfRange(1, buf.size); continue }
                if (!whole || buf.size < i + n) break
                out += buf.copyOfRange(i, i + n.toInt())
                buf = buf.copyOfRange(i + n.toInt(), buf.size)
            }
            return out
        }
        fun reset() { buf = ByteArray(0) }
        companion object { const val MAX_FRAME = 8_192L }
    }

    /** The 128×64 screen: 8 pages of 128 columns, the low bit on top. */
    fun pixel(frame: ByteArray, x: Int, y: Int): Boolean =
        frame.size >= 1024 && (frame[(y / 8) * 128 + x].toInt() shr (y % 8) and 1) == 1
}
