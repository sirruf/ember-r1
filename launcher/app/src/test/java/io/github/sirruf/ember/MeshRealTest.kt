package io.github.sirruf.ember

import io.github.sirruf.ember.mesh.MeshCodec
import org.junit.Test

class MeshRealTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    /** Frames a Heltec V3 (Meshtastic 2.7) sent at the start; skipping unknown fields must stay in step. */
    @Test fun realFrames() {
        val my = MeshCodec.fromRadio(hex("1a2d08d8d7e3da0d40d30758f8eb016210678fb039b083e022455433ec52e7a32f6a0968656c7465632d763378c801"))
        org.junit.Assert.assertEquals(io.github.sirruf.ember.mesh.FromRadio.MyInfo(0xdb58ebd8L), my)
        listOf("1a2d08d8d7e3da0d40d30758f8eb016210678fb039b083e022455433ec52e7a32f6a0968656c7465632d763378c801",
            "8a0105109901181e", "6a220a0e322e372e32362e35346530643864101818012001280140ab06482b580160800a",
            "2a13121108901c1001287838ab06506458ac026802", "2a091a07203c38ac02400a", "2a052a0308ac02").forEach {
            MeshCodec.fromRadio(hex(it)) // throws on a bad parse
        }
    }
}
