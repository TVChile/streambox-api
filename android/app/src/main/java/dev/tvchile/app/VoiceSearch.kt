package dev.tvchile.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

// Buscar películas y series con la voz (1.9.180, pedido del usuario 17-11: la gente mayor no tiene que escribir letra
// por letra con las flechas). Usa el reconocimiento de voz del propio equipo (el de Google en Android TV y en los
// celulares): se dice el nombre, el texto entra en el buscador y se busca como si se hubiera escrito.
// Consumo: 0 peticiones propias (la voz la reconoce el equipo); la búsqueda es la de siempre.
class VoiceSearch(private val a: ComponentActivity, private val field: EditText) {
    private val launcher = a.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        // 13-12 (el usuario: «si hablo de nuevo debe reemplazar lo anterior, no escribir junto»): lo dicho reemplaza
        // siempre todo el texto. Se suelta lo que el teclado tenía «a medio escribir» (si no, al volver a la pantalla el
        // teclado podía devolverlo y quedaba pegado a lo nuevo) y se le avisa al teclado que el texto cambió entero
        if (text.isNotEmpty()) {
            val imm = a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            field.text?.let { android.view.inputmethod.BaseInputConnection.removeComposingSpans(it) }
            field.text?.clear()
            field.setText(text); field.setSelection(text.length)
            imm.restartInput(field)
        }
    }

    fun start() {
        // Lo que el teclado tenía a medio escribir se da por terminado antes de abrir el micrófono
        field.text?.let { android.view.inputmethod.BaseInputConnection.removeComposingSpans(it) }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CL")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Di el nombre de la película o serie")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try { launcher.launch(i) }
        catch (_: ActivityNotFoundException) { Toast.makeText(a, "Este equipo no tiene búsqueda por voz", Toast.LENGTH_LONG).show() }
        catch (_: Exception) { Toast.makeText(a, "No se pudo abrir la búsqueda por voz", Toast.LENGTH_LONG).show() }
    }
}
