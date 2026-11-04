package dev.tvchile.app.tv

import android.os.Bundle
import androidx.fragment.app.FragmentActivity

// La app nativa de TV: muestra la pantalla de inicio (HomeFragment). Es el lanzador en televisores (ver el manifiesto).
class TvActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = android.R.id.content
        if (supportFragmentManager.findFragmentById(id) == null) {
            supportFragmentManager.beginTransaction().replace(id, HomeFragment()).commit()
        }
    }
}
