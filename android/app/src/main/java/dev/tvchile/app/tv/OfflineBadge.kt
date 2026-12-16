package dev.tvchile.app.tv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.tvchile.app.R
import java.lang.ref.WeakReference

// Aviso «Sin internet · Reconectando» (1.9.354, pedido del usuario 04-12: «cuando realmente no haya internet, un mensaje
// sutil arriba a la derecha y apenas vuelva algo que desaparezca»; eligió la demo «G · isla compacta»: píldora negra de
// una línea con el ícono de wifi tachado en ámbar). Va en TODAS las pantallas (se agrega encima de cada una).
// 1.9.355 (pedido del usuario: «un poquito más grande y que aparezca abajo centrado»): ~20 % más grande, abajo al centro
// y entra subiendo (antes arriba a la derecha, bajo la hora).
// - Sale solo si la falta de internet dura 4 s seguidos (un corte de un instante no lo muestra).
// - Se va apenas vuelve: una red con internet, o cualquier respuesta que llegue por la red de la app.
// - «Sin internet» = Android no ve NINGUNA red con internet, o (si este equipo alguna vez comprobó internet con
//   Android: `seenValidated`) ninguna red está comprobada (wifi conectado pero sin salida) y la app no recibió nada en 20 s.
//   Así un equipo que nunca comprueba (algunas TV box) no queda con el aviso pegado.
// - Solo escucha la red con alguna pantalla a la vista. 0 peticiones (lo dice Android); mientras se ve el aviso en el caso
//   «wifi sin salida», cada 15 s se le pide a Android que vuelva a comprobar (lo hace él).
object OfflineBadge {
    private const val SHOW_DELAY_MS = 4_000L
    private const val RECHECK_MS = 15_000L
    private const val NET_GRACE_MS = 20_000L

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    private var cm: ConnectivityManager? = null
    private var cb: ConnectivityManager.NetworkCallback? = null
    private var top: WeakReference<Activity>? = null
    private var started = 0
    private var shown = false
    private var pendingSince = 0L
    @Volatile private var showing = false
    @Volatile private var lastResponseAt = 0L
    private var seenValidated: Boolean? = null

    /** Lo llama App.onCreate. */
    fun install(a: Application) {
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(act: Activity) { started++; top = WeakReference(act); startWatching(); place(act) }
            override fun onActivityResumed(act: Activity) { top = WeakReference(act); place(act) }
            override fun onActivityStopped(act: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) stopWatching()
            }
            override fun onActivityPaused(act: Activity) {}
            override fun onActivityCreated(act: Activity, b: Bundle?) {}
            override fun onActivitySaveInstanceState(act: Activity, b: Bundle) {}
            override fun onActivityDestroyed(act: Activity) { if (top?.get() === act) top = null }
        })
    }

    /** Lo llama la red de la app (Net) con cada respuesta: hay internet. Muy barato (una escritura). */
    fun gotResponse() {
        lastResponseAt = SystemClock.elapsedRealtime()
        if (showing) ui.post { evaluate() }
    }

    private fun startWatching() {
        if (cb != null) { evaluate(); return }
        val m = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        cm = m
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { ui.post { evaluate() } }
            override fun onLost(n: Network) { ui.post { evaluate() } }
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) { ui.post { evaluate() } }
        }
        try {
            m.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), c)
            cb = c
        } catch (_: Exception) {}
        evaluate()
    }

    private fun stopWatching() {
        cb?.let { c -> runCatching { cm?.unregisterNetworkCallback(c) } }
        cb = null
        ui.removeCallbacks(tick)
        pendingSince = 0L
    }

    private val tick = Runnable { evaluate() }
    internal fun recheck() = evaluate() // pruebas

    /** ¿Sin internet ahora? */
    internal fun offlineNow(): Boolean {
        NetWatch.testOnline?.let { return !it }
        if (android.os.Build.FINGERPRINT == "robolectric") return false
        val m = cm ?: return false
        var internet = false
        var validated = false
        try {
            @Suppress("DEPRECATION")
            for (n in m.allNetworks) {
                val c = m.getNetworkCapabilities(n) ?: continue
                if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                internet = true
                if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) validated = true
            }
        } catch (_: Exception) { return false } // si no se puede saber, no se avisa
        val prefs = app.getSharedPreferences("net", Context.MODE_PRIVATE)
        if (seenValidated == null) seenValidated = prefs.getBoolean("seenValidated", false)
        if (validated && seenValidated != true) { seenValidated = true; prefs.edit().putBoolean("seenValidated", true).apply() }
        if (!internet) return true
        if (validated || seenValidated != true) return false
        // Wifi conectado pero Android dice que no sale: solo si la app tampoco recibió nada hace rato
        return SystemClock.elapsedRealtime() - lastResponseAt > NET_GRACE_MS
    }

    // 16-12 (reporte de trabas de la TV box de Entel: 0,4 s del hilo de la pantalla preguntando a Android por las redes):
    // la consulta va en un hilo de fondo y la pantalla solo recibe el resultado. Android avisa cambios de la red muy seguido
    // (la señal del wifi): si ya hay una consulta en camino, no se pide otra
    private val bg by lazy { LowPriority.idle1(LowPriority.factory("sin-internet")) }
    private val asking = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun evaluate() {
        ui.removeCallbacks(tick)
        if (started == 0) return
        if (android.os.Build.FINGERPRINT == "robolectric" || NetWatch.testOnline != null) { apply(offlineNow()); return }
        if (!asking.compareAndSet(false, true)) return
        bg.execute {
            val off = runCatching { offlineNow() }.getOrDefault(false)
            asking.set(false)
            ui.post { apply(off) }
        }
    }

    private fun apply(off: Boolean) {
        if (started == 0) return
        val now = SystemClock.elapsedRealtime()
        if (!off) { pendingSince = 0L; setShown(false); return }
        if (shown) {
            // Mientras se ve: que Android vuelva a comprobar el wifi sin salida (no espera su propio plazo, que puede ser largo)
            if (android.os.Build.FINGERPRINT == "robolectric") runCatching { cm?.let { m -> m.activeNetwork?.let { m.reportNetworkConnectivity(it, true) } } }
            else bg.execute { runCatching { cm?.let { m -> m.activeNetwork?.let { m.reportNetworkConnectivity(it, true) } } } }
            ui.postDelayed(tick, RECHECK_MS)
            return
        }
        if (pendingSince == 0L) pendingSince = now
        val left = SHOW_DELAY_MS - (now - pendingSince)
        if (left <= 0) { setShown(true); ui.postDelayed(tick, RECHECK_MS) } else ui.postDelayed(tick, left)
    }

    private fun setShown(v: Boolean) {
        if (shown == v) return
        shown = v
        showing = v
        top?.get()?.let { place(it) }
    }

    // ---- Dibujo ----

    private fun dp(ctx: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    /** Pone (o quita) el aviso en esta pantalla según el estado. */
    private fun place(a: Activity) {
        if (a.isFinishing) return
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        var v = root.findViewById<View>(R.id.offlineBadge)
        if (!shown) {
            if (v != null && v.visibility == View.VISIBLE && v.tag != "out") {
                v.tag = "out"
                v.animate().cancel()
                v.animate().alpha(0f).translationY(dp(a, 24f)).setDuration(200).withLayer()
                    .withEndAction { v.visibility = View.GONE; v.tag = null }.start()
            }
            return
        }
        if (v == null) { v = build(a); root.addView(v) }
        position(a, v)
        if (v.visibility == View.VISIBLE && v.tag != "out") return
        v.tag = null
        v.animate().cancel()
        v.visibility = View.VISIBLE
        v.alpha = 0f
        v.translationY = dp(a, 28f)
        v.animate().alpha(1f).translationY(0f).setDuration(280)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).withLayer().start()
    }

    /** Abajo al centro (en el celular, sobre la barra del sistema). */
    private fun position(a: Activity, v: View) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        var bottom = dp(a, 28f).toInt()
        v.rootView?.rootWindowInsets?.let { @Suppress("DEPRECATION") bottom += it.systemWindowInsetBottom }
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = bottom
        v.layoutParams = lp
    }

    private fun build(a: Activity): View {
        val ctx: Context = a
        val pill = LinearLayout(ctx).apply {
            id = R.id.offlineBadge
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Sin internet. Reconectando"
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 100f)
                setColor(Color.argb(240, 8, 8, 10))
                setStroke(dp(ctx, 1f).toInt().coerceAtLeast(1), Color.argb(20, 255, 255, 255))
            }
            elevation = dp(ctx, 10f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, o: Outline) { o.setRoundRect(0, 0, view.width, view.height, view.height / 2f) }
            }
            setPadding(dp(ctx, 7f).toInt(), dp(ctx, 7f).toInt(), dp(ctx, 20f).toInt(), dp(ctx, 7f).toInt())
        }
        val circle = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(41, 255, 176, 32)) }
        }
        circle.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_wifi_off) },
            FrameLayout.LayoutParams(dp(ctx, 22f).toInt(), dp(ctx, 22f).toInt(), Gravity.CENTER))
        pill.addView(circle, LinearLayout.LayoutParams(dp(ctx, 38f).toInt(), dp(ctx, 38f).toInt()))
        fun text(s: String, color: Int, bold: Boolean, left: Float) = TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            pill.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = dp(ctx, left).toInt() })
        }
        text("Sin internet", Color.WHITE, true, 12f)
        text("·", 0xFFA8A8AE.toInt(), false, 10f)
        text("Reconectando", 0xFFA8A8AE.toInt(), false, 10f)
        pill.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        return pill
    }
}
