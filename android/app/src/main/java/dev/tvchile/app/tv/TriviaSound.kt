package dev.tvchile.app.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import dev.tvchile.app.R

// Música y efectos de la trivia (08-12, pedido del usuario: «faltan sonido, música»). Todo es original: lo compone y
// sintetiza scripts/trivia-sonidos.py (sin muestras de nadie) y va en la APK (~230 KB, res/raw/trivia_*.ogg).
// La música se repite sin corte y suena bajita; los efectos van por SoundPool (cargados una vez). Se apaga y prende
// desde la portada del juego (prefs `trivia`/`sound`, encendido de fábrica). 0 peticiones.
class TriviaSound(private val ctx: Context) {
    enum class Fx(val res: Int) {
        MOVE(R.raw.trivia_mover), OK(R.raw.trivia_ok), RIGHT(R.raw.trivia_correcto), WRONG(R.raw.trivia_error),
        TICK(R.raw.trivia_tic), TIMEOUT(R.raw.trivia_tiempo), LIFELINE(R.raw.trivia_comodin), ROUND(R.raw.trivia_ronda),
        WIN(R.raw.trivia_final), LOSE(R.raw.trivia_perdio),
    }

    private val prefs = ctx.getSharedPreferences("trivia", Context.MODE_PRIVATE)
    var on: Boolean = prefs.getBoolean("sound", true)
        private set
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val pool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build()
    private val ids = HashMap<Fx, Int>()
    private var music: MediaPlayer? = null
    private var wantMusic = false
    private var paused = false

    init { Fx.values().forEach { ids[it] = pool.load(ctx, it.res, 1) } }

    fun play(fx: Fx, vol: Float = 1f) {
        if (!on) return
        ids[fx]?.let { pool.play(it, vol, vol, 1, 0, 1f) }
    }

    /** La música de fondo: suena mientras [want] y el sonido esté encendido. */
    fun music(want: Boolean) {
        wantMusic = want
        applyMusic()
    }

    fun toggle(): Boolean {
        on = !on
        prefs.edit().putBoolean("sound", on).apply()
        if (!on) pool.autoPause()
        applyMusic()
        return on
    }

    fun pause() { paused = true; applyMusic(); pool.autoPause() }
    fun resume() { paused = false; applyMusic() }

    private fun applyMusic() {
        val should = on && wantMusic && !paused
        if (should) {
            val m = music ?: runCatching {
                MediaPlayer.create(ctx, R.raw.trivia_musica)?.apply { isLooping = true; setVolume(0.32f, 0.32f) }
            }.getOrNull()?.also { music = it }
            if (m != null && !m.isPlaying) runCatching { m.start() }
        } else music?.let { if (it.isPlaying) runCatching { it.pause() } }
    }

    fun release() {
        music?.release(); music = null
        pool.release()
    }
}
