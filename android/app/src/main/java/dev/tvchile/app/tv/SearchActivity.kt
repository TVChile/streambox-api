package dev.tvchile.app.tv

import android.os.Bundle
import androidx.fragment.app.FragmentActivity

class SearchActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = android.R.id.content
        if (supportFragmentManager.findFragmentById(id) == null) {
            supportFragmentManager.beginTransaction().replace(id, SearchFragment()).commit()
        }
    }
}
