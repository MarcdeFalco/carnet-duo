package app.carnetduo

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Réglages de l'appli (communs à tous les cahiers). */
object Prefs {
    private var sp: SharedPreferences? = null

    /** Liseuses Onyx Boox (Note Air, etc.). */
    val isBoox: Boolean = listOf(Build.MANUFACTURER, Build.BRAND, Build.MODEL).any {
        it.contains("onyx", ignoreCase = true) || it.contains("boox", ignoreCase = true)
    }

    /** Mode encre électronique : contraste, niveaux de gris, pas d'animation, tracé compatible. */
    var eInk by mutableStateOf(false)
        private set

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("reglages", Context.MODE_PRIVATE)
        sp = p
        eInk = p.getBoolean("eink", isBoox)
    }

    fun updateEInk(v: Boolean) {
        eInk = v
        sp?.edit()?.putBoolean("eink", v)?.apply()
    }
}
