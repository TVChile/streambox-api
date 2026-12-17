package dev.tvchile.subir

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// ¿El MKV trae índice de saltos? (17-12, Avengers: Doomsday no se podía adelantar). MKV hechos con ffmpeg: uno a un
// archivo (índice al final, anotado en el SeekHead) y otro por una tubería (sin índice: así quedan muchos MKV a mano)
class RemuxTest {
    private fun bytes(name: String) = javaClass.classLoader!!.getResourceAsStream("mkv/$name")!!.readBytes()
    private fun check(b: ByteArray) = Remux.mkvHasIndex(b.copyOf(minOf(65_536, b.size))) { at, n ->
        if (at < 0 || at + n > b.size) null else b.copyOfRange(at.toInt(), (at + n).toInt())
    }

    @Test fun conIndice() = assertEquals(true, check(bytes("con.mkv")))
    @Test fun sinIndice() = assertEquals(false, check(bytes("sin.mkv")))
    @Test fun pistasAlFinalConIndice() = assertEquals(true, check(bytes("pistas-al-final.mkv")))
    @Test fun noEsMkv() = assertNull(check(ByteArray(4096) { 0x47 }))
}
