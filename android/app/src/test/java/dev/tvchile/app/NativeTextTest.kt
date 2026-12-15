package dev.tvchile.app

import org.junit.Assert.assertTrue
import org.junit.Test

// 15-12: en el reporte de un cierre nativo, el hilo que se cerró (el del «abort») va primero aunque venga al final.
class NativeTextTest {
    @Test fun elHiloQueSeCerroVaPrimero() {
        val head = List(8) { "cabecera $it" }
        val otros = List(3000) { "otro hilo línea $it" }
        val cerrado = listOf("MediaCodec_looper", "abort(", "art::Runtime::Abort(char const*)", "android::JMediaCodec::handleCallback")
        val txt = CrashLog.nativeText(head + otros + cerrado)
        assertTrue(txt.length <= 15_000)
        val i = txt.indexOf("== hilo que se cerró ==")
        assertTrue(i in 1..400)
        assertTrue(txt.indexOf("JMediaCodec::handleCallback") in i..2000)
    }

    @Test fun sinAbortQuedaIgual() {
        val l = List(20) { "línea $it" }
        assertTrue(CrashLog.nativeText(l) == l.joinToString("\n"))
    }
}
