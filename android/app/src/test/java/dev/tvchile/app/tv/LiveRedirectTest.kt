package dev.tvchile.app.tv

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// Saltos del redirector (1.9.163): la lista pedida a una dirección que redirige queda anotada con su dirección final;
// los trozos de video no se anotan; olvidarla vuelve a la original
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveRedirectTest {
    @Test fun recuerdaElSalto() {
        // servidor mínimo: /redir/* → 302 a /final/*; /final/* → 200
        val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { so ->
                        val reqLine = so.getInputStream().bufferedReader().readLine() ?: return@use
                        val path = reqLine.split(" ")[1]
                        val out = so.getOutputStream()
                        val resp = if (path.startsWith("/redir/")) {
                            val to = "/final/" + path.removePrefix("/redir/").substringBefore("?") + if (path.contains(".m3u8")) "?sid=1" else ""
                            "HTTP/1.1 302 Found\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else "HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\n#EXTM3U\n"
                        out.write(resp.toByteArray()); out.flush()
                    }
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${srv.localPort}"
            val ds = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setTransferListener(LiveRedirect.listener).createDataSource()
            fun read(path: String) { ds.open(DataSpec(Uri.parse(base + path))); ds.read(ByteArray(64), 0, 64); ds.close() }
            read("/redir/canal.m3u8")
            assertEquals("$base/final/canal.m3u8?sid=1", LiveRedirect.use("$base/redir/canal.m3u8"))
            read("/redir/trozo.ts")
            assertNull("los trozos no se anotan", LiveRedirect.use("$base/redir/trozo.ts"))
            LiveRedirect.forget("$base/redir/canal.m3u8")
            assertNull(LiveRedirect.use("$base/redir/canal.m3u8"))
        } finally { srv.close() }
    }
}
