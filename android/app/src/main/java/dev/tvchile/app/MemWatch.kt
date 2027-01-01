package dev.tvchile.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Vigilante de la memoria de la app (09-12, el usuario: «estaba viendo Cómo entrenar a tu dragón (2010) y se cerró y me
 * llevó a los canales, me pasó 2 veces»). La TV box ya se había cerrado el 08-12 tres veces por falta de memoria
 * (OutOfMemoryError con 255 de 256 MB usados) tras 20–25 min viendo En vivo o una serie; 8 min antes Android ya había
 * cerrado las pantallas de atrás (búsqueda, ficha, En vivo) para recuperar memoria: por eso al cerrarse se caía en los
 * canales. Una película larga simulada en las pruebas (MemoriaLargaTest) no acumula memoria, así que la causa está en el
 * equipo real y no se pudo ver desde aquí. Esto:
 *  1) cada 20 s mira cuánta memoria usa la app (solo con alguna pantalla a la vista); 0 peticiones;
 *  2) desde el 75 % suelta lo que se puede volver a armar sin cortar lo que se ve (imágenes en memoria, el canal de En
 *     vivo que quedó detrás de la película: [relief]), como mucho 1 vez por minuto;
 *  3) al pasar el 70 % y el 85 % (1 vez cada uno por proceso) manda un reporte «memoria» con qué hay ocupado (hilos por
 *     nombre, imágenes de Glide, memoria nativa, la pantalla y cuánto lleva abierta), para encontrar la causa;
 *  4) deja anotada la última medición en el equipo: si Android mata la app sin que alcance a avisar, el reporte de
 *     cierre del arranque siguiente la lleva ([last]).
 * Consumo: 0 Worker/D1 salvo ≤ 2 reportes por apertura, y solo si la memoria de verdad se acerca al límite.
 */
object MemWatch {
    private const val EVERY_MS = 20_000L
    private const val RELIEF_PCT = 75
    private val REPORT_PCT = intArrayOf(70, 85)
    private val ui = Handler(Looper.getMainLooper())
    private var app: Context? = null
    @Volatile private var visible = 0
    private var reported = 0 // cuántos umbrales de REPORT_PCT ya se avisaron en este proceso
    private var lastRelief = 0L
    private var lastSavedPct = -100
    private var lastSavedAt = 0L
    private val born = SystemClock.elapsedRealtime()
    /** Pantallas que pueden soltar algo cuando falta memoria (En vivo detrás de la película). */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun install(ctx: Context) { app = ctx.applicationContext }

    /**
     * 15-12 (la TV box de Entel se cerró 2 veces el 14-12 con la memoria llena tras horas de uso; el reporte decía 191 de
     * 256 MB con el canal sin nada guardado y soltar las imágenes no bajaba nada): pantallas cerradas que siguen en
     * memoria. Cada pantalla que se cierra se anota con una referencia débil; en el reporte, tras limpiar la memoria,
     * las que siguen vivas son una fuga (con todas sus vistas e imágenes). 0 peticiones.
     */
    private class Closed(val name: String, val at: Long, val ref: java.lang.ref.WeakReference<Any>)
    private val closedRefs = java.util.ArrayList<Closed>()
    fun closed(a: Any) = synchronized(closedRefs) {
        closedRefs.removeAll { it.ref.get() == null }
        closedRefs += Closed(a.javaClass.simpleName, SystemClock.elapsedRealtime(), java.lang.ref.WeakReference(a))
    }
    /** «TvActivity×3, DetailActivity×1»: pantallas cerradas hace más de 1 min que siguen en memoria ("" si ninguna). */
    fun retained(): String = synchronized(closedRefs) {
        closedRefs.removeAll { it.ref.get() == null }
        val old = SystemClock.elapsedRealtime() - 60_000L
        closedRefs.filter { it.at < old }.groupingBy { it.name }.eachCount().entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key}×${it.value}" }
    }
    fun listen(f: () -> Unit) { listeners += f }
    fun unlisten(f: () -> Unit) { listeners -= f }

    /** Una pantalla quedó a la vista / dejó de estarlo (App). */
    fun started() { if (visible++ == 0) { ui.removeCallbacks(tick); ui.postDelayed(tick, EVERY_MS) } }
    fun stopped() { visible = (visible - 1).coerceAtLeast(0); if (visible == 0) ui.removeCallbacks(tick) }

    private val tick = object : Runnable {
        override fun run() {
            runCatching { check() }
            if (visible > 0) ui.postDelayed(this, EVERY_MS)
        }
    }

    /**
     * 01-01-2027 (el usuario: «la app está ultrapegada»): la TV box de Entel se congeló en el Catálogo con la app ocupando 495 MB
     * y todos sus hilos esperando memoria. La medición de siempre mira solo la memoria de Java (40 MB en ese momento): esto
     * anota de qué es TODA la memoria de la app (Java, nativa, tarjeta gráfica, código) y cuánta le queda al equipo. Si al
     * equipo le queda poca, suelta lo que no se está viendo. De fondo, con la pantalla quieta, como mucho 1 cada 20 min
     * ([que]: la pantalla). 0 peticiones nuevas (va en el paquete del reporte de tiempos).
     */
    private var lastSnap = 0L
    fun snapshot(que: String) {
        val ctx = app ?: return
        if (android.os.Build.FINGERPRINT == "robolectric") return
        val now = SystemClock.elapsedRealtime()
        if (lastSnap > 0 && now - lastSnap < 20 * 60_000L) return
        lastSnap = now
        Bg.thread("memoria") { runCatching {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
            val sys = android.app.ActivityManager.MemoryInfo().also { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it) }
            val tight = sys.lowMemory || sys.availMem < sys.threshold * 3 / 2
            val mi = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
            fun mb(k: String) = (mi.getMemoryStat("summary.$k")?.toLongOrNull() ?: 0L) / 1024
            TimingReport.add(ctx, "memoria", JSONObject().put("aviso", "foto").put("que", que).put("totalMb", mi.totalPss / 1024)
                .put("javaMb", mb("java-heap")).put("nativaMb", mb("native-heap")).put("graficaMb", mb("graphics")).put("codigoMb", mb("code"))
                .put("otraMb", mb("private-other")).put("swapMb", mb("total-swap")).put("equipoMb", sys.totalMem shr 20).put("libreMb", sys.availMem shr 20)
                .put("pocaMemoria", tight).put("hilos", Thread.activeCount()).put("abiertaMin", (now - born) / 60_000)
                .put("pantallas", JSONArray(CrashLog.screensNow().takeLast(6))))
            if (tight) ui.post { runCatching {
                dev.tvchile.app.tv.EpgArt.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                dev.tvchile.app.tv.WhiteLogos.trim()
                for (f in listeners) runCatching { f() } // En vivo tapado: suelta su canal
            } }
        } }
    }

    fun usedPct(): Int {
        val rt = Runtime.getRuntime()
        return (((rt.totalMemory() - rt.freeMemory()) * 100) / rt.maxMemory()).toInt()
    }

    private fun check() {
        val ctx = app ?: return
        var pct = usedPct()
        val now = SystemClock.elapsedRealtime()
        if (pct >= RELIEF_PCT && now - lastRelief > 60_000L) {
            lastRelief = now
            val before = pct
            relief(ctx)
            pct = usedPct()
            report(ctx, before, pct, forced = false)
        }
        if (reported < REPORT_PCT.size && pct >= REPORT_PCT[reported]) {
            while (reported < REPORT_PCT.size && pct >= REPORT_PCT[reported]) reported++
            report(ctx, pct, pct, forced = true)
        }
        // La última medición, en el equipo: si cambió 5 puntos o más, o cada 2 min
        if (kotlin.math.abs(pct - lastSavedPct) >= 5 || now - lastSavedAt > 120_000L) {
            lastSavedPct = pct; lastSavedAt = now
            val rt = Runtime.getRuntime()
            val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) +
                " · $pct % (${(rt.totalMemory() - rt.freeMemory()) shr 20} de ${rt.maxMemory() shr 20} MB) · ${CrashLog.lastScreen()}"
            ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE).edit().putString("mem", line).apply()
        }
    }

    /** Lo último que se midió (para el reporte de un cierre). */
    fun last(ctx: Context): String = ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE).getString("mem", "").orEmpty()

    /**
     * Cuántos objetos hay de cada tipo que puede crecer (15-12). Usa la cuenta de la máquina de Android (recorre la
     * memoria una vez: ~0,1–0,5 s en una TV box), solo al armar un reporte (≤ 2–3 por apertura). Si Android no la
     * deja usar, no va.
     */
    private fun counts(): String {
        val kinds = listOf<Pair<String, Class<*>>>(
            "pantallas" to android.app.Activity::class.java,
            "vistas" to android.view.View::class.java,
            "imagenes" to android.graphics.Bitmap::class.java,
            "reproductores" to androidx.media3.exoplayer.ExoPlayer::class.java,
            "fuentesHls" to androidx.media3.exoplayer.hls.HlsMediaSource::class.java,
            "colas" to androidx.media3.exoplayer.source.SampleQueue::class.java,
            "bloques64k" to androidx.media3.exoplayer.upstream.Allocation::class.java,
            "trozosCache" to androidx.media3.datasource.cache.CacheSpan::class.java,
            "decodificadores" to android.media.MediaCodec::class.java,
            "json" to org.json.JSONObject::class.java,
            "hilos" to Thread::class.java,
        )
        val vm = Class.forName("dalvik.system.VMDebug")
        val n = runCatching {
            vm.getDeclaredMethod("countInstancesOfClasses", arrayOf<Class<*>>()::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, kinds.map { it.second }.toTypedArray(), true) as LongArray
        }.getOrElse { // de a una (otra forma de la misma cuenta, por si Android no deja usar la de varias)
            val one = vm.getDeclaredMethod("countInstancesOfClass", Class::class.java, Boolean::class.javaPrimitiveType)
            LongArray(kinds.size) { one.invoke(null, kinds[it].second, true) as Long }
        }
        return kinds.indices.joinToString(", ") { "${kinds[it].first} ${n[it]}" }
    }

    /** Suelta lo que se vuelve a armar solo, sin cortar lo que se ve. */
    private fun relief(ctx: Context) {
        // 16-12 (el usuario: «los pósters se demoran en cargar»): desde Android 8 las imágenes (Glide, logos blancos) viven
        // FUERA de esta memoria (la de Java, la que se mide aquí): soltarlas no la bajaba nada (los reportes de la TV box y
        // del Xiaomi: «trasSoltar» casi igual que antes) y, como seguía alta, cada minuto se soltaban todas y los pósters
        // y logos se volvían a leer del disco uno por uno. Ahora solo en Android 7 o menos, donde sí ocupan esta memoria.
        // Si a Android le falta memoria de verdad, él mismo se lo pide a Glide (onTrimMemory) y a la app (App.onTrimMemory)
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
            runCatching { com.bumptech.glide.Glide.get(ctx).clearMemory() }
            runCatching { dev.tvchile.app.tv.WhiteLogos.trim() }
        }
        runCatching { dev.tvchile.app.tv.EpgArt.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) } // sus JPEG sí están en esta memoria
        for (f in listeners) runCatching { f() }
        Runtime.getRuntime().gc()
    }

    private fun report(ctx: Context, before: Int, after: Int, forced: Boolean) {
        val rt = Runtime.getRuntime()
        val ev = JSONObject()
            .put("pct", before).put("trasSoltar", after).put("aviso", if (forced) "umbral" else "soltó")
            .put("usadaMb", (rt.totalMemory() - rt.freeMemory()) shr 20).put("maxMb", rt.maxMemory() shr 20)
            .put("nativaMb", android.os.Debug.getNativeHeapAllocatedSize() shr 20)
            .put("abiertaMin", (SystemClock.elapsedRealtime() - born) / 60_000)
            .put("pantalla", CrashLog.lastScreen())
            .put("pantallas", JSONArray(CrashLog.screensNow().takeLast(6)))
        // 15-12: cuántas hay en memoria de lo que puede crecer (para saber QUÉ llena la memoria en la TV box)
        runCatching { counts().takeIf { it.isNotEmpty() }?.let { ev.put("instancias", it) } }
        // Pantallas cerradas que siguen en memoria (tras la limpieza de relief o la de recién: el gc de arriba)
        runCatching { if (forced) rt.gc(); retained().takeIf { it.isNotEmpty() }?.let { ev.put("retenidas", it) } }
        runCatching {
            val mc = com.bumptech.glide.Glide.get(ctx)
            val f = mc.javaClass.getDeclaredField("memoryCache").apply { isAccessible = true }.get(mc)
            (f as? com.bumptech.glide.load.engine.cache.MemoryCache)?.let { ev.put("glideMb", it.currentSize shr 20) }
        }
        // 14-12: reproductores de En vivo vivos y su video en memoria; lo guardado para retroceder; la guía
        runCatching { ev.put("envivo", dev.tvchile.app.tv.GatedLoadControl.summary()) }
        runCatching { ev.put("retroceder", dev.tvchile.app.tv.LiveRewind.summary()) }
        // Hilos por nombre (sin números): un hilo que se repite muchas veces delata un trabajo que no termina
        runCatching {
            val all = Thread.getAllStackTraces().keys
            ev.put("hilos", all.size)
            val groups = all.groupingBy { it.name.replace(Regex("[0-9]+"), "#") }.eachCount()
                .entries.sortedByDescending { it.value }.take(10).joinToString(", ") { "${it.key}×${it.value}" }
            ev.put("hilosTop", groups)
        }
        TimingReport.add(ctx, "memoria", ev)
        TimingReport.flush(ctx)
    }
}
