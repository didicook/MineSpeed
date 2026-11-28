package vn.tocdo.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class Lang(val code: String) { VI("vi"), EN("en") }

/**
 * UI language (Vietnamese by default, English optional; ⚙ → Ngôn ngữ / Language).
 * Backed by Compose state so the phone UI recomposes immediately when it changes;
 * the service, Android Auto screen and bubble pick it up on their next update.
 */
object I18n {
    var lang by mutableStateOf(Lang.VI)

    fun load(prefs: Prefs) { lang = prefs.language }
}

/** Pick the string for the current UI language. */
fun tr(vi: String, en: String): String = if (I18n.lang == Lang.VI) vi else en

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        I18n.load(Prefs(this))
    }
}
