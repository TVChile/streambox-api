package dev.tvchile.app.tv

import android.content.Context
import android.os.SystemClock
import dev.tvchile.app.phone.RowModel
import dev.tvchile.app.phone.searchCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * «30 filas más» (27-12, pedidos del usuario: «quiero que las filas del catálogo después de casi llegar al final cargue
 * unas 30 más», «tipo Netflix»; TV y celular): al quedar [AHEAD] filas o menos por debajo de lo que se ve, se pide la página
 * siguiente (/v1/home/more, mas.js: según los gustos del perfil) y sus filas se AGREGAN al final, sin tocar las que ya están
 * (el foco y lo deslizado no se mueven). Sigue hasta que la API dice que no hay más (~5 páginas).
 * Consumo: 1 petición por cada ~30 filas y solo si se baja hasta allá.
 */
class HomeMore(private val ctx: Context, private val scope: CoroutineScope, private val gone: () -> Boolean, private val added: (List<RowModel>) -> Unit) {
    /** Las filas ya traídas, en orden. */
    var rows: List<RowModel> = emptyList(); private set
    /** Cambia solo cuando lo ya traído se volvió a pedir (cambios de /mifuente), no al agregar. */
    var version = 0; private set
    private var page = 0
    private var done = false
    private var job: Job? = null
    private var failedAt = 0L

    /** [last]: la última fila a la vista (o la enfocada); [total]: cuántas hay. */
    fun near(last: Int, total: Int) {
        if (done || job?.isActive == true || total <= 0 || total - 1 - last > AHEAD) return
        if (failedAt > 0 && SystemClock.elapsedRealtime() - failedAt < RETRY_MS) return
        job = scope.launch {
            val r = runCatching { Api.homeMore(ctx, page + 1) }.getOrNull()
            if (gone() || !isActive) return@launch
            if (r == null) { failedAt = SystemClock.elapsedRealtime(); return@launch }
            failedAt = 0; page++; done = !r.second
            val names = rows.mapTo(HashSet()) { it.title }
            val fresh = models(r.first).filter { names.add(it.title) }
            rows = rows + fresh
            if (fresh.isNotEmpty()) added(fresh)
        }
    }

    /** Otro perfil: se parte de cero. */
    fun reset() { job?.cancel(); job = null; rows = emptyList(); page = 0; done = false; failedAt = 0; version++ }

    /** Cambió un nombre o póster en /mifuente: se vuelve a pedir lo ya traído. */
    fun refresh(then: () -> Unit) {
        if (page == 0) return
        job?.cancel()
        job = scope.launch {
            val all = ArrayList<RowModel>()
            for (n in 1..page) all += models((runCatching { Api.homeMore(ctx, n) }.getOrNull() ?: return@launch).first)
            if (gone() || !isActive) return@launch
            rows = all.distinctBy { it.title }; version++; then()
        }
    }

    private fun models(l: List<Api.Row>) = l.map { r -> RowModel(r.title, r.items.map { searchCard(it) }, type = r.type) }

    companion object {
        const val AHEAD = 12
        const val RETRY_MS = 4000L
        /** Las filas de más que no se llaman igual que una del inicio (la lista reconoce cada fila por su nombre). */
        fun without(more: List<RowModel>, base: List<RowModel>): List<RowModel> {
            val names = base.mapTo(HashSet()) { it.title }
            return more.filter { it.title !in names }
        }
    }
}
