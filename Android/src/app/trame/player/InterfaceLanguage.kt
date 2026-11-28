package app.trame.player

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

class TrameApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        InterfaceLanguage.load(this)
    }
}

internal object InterfaceLanguage {
    val options = linkedMapOf("fr" to "Français", "en" to "English", "es" to "Español", "it" to "Italiano",
        "de" to "Deutsch", "nl" to "Nederlands", "fr-BE" to "Français (Belgique)",
        "nl-BE" to "Nederlands (België)", "de-BE" to "Deutsch (Belgien)")
    private var entries: Map<String, Map<String, String>> = emptyMap()
    @Volatile var tag = "fr"
        private set
    val locale: Locale get() = Locale.forLanguageTag(tag)
    fun load(context: Context) {
        tag = context.getSharedPreferences("display", 0).getString("interfaceLanguage", "fr") ?: "fr"
        entries = context.assets.open("interface.tsv").bufferedReader().use { reader ->
            val header = reader.readLine().split('\t')
            reader.lineSequence().associate { line ->
                val row = line.split('\t')
                row.first() to header.zip(row).toMap()
            }
        }
    }
    fun choose(context: Context, value: String) {
        tag = value
        context.getSharedPreferences("display", 0).edit().putString("interfaceLanguage", value).apply()
    }
    fun context(base: Context): Context = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
        setLocale(InterfaceLanguage.locale)
    })
    fun text(key: String): String = entries[key]?.get(locale.language) ?: key
    fun sourceName(source: String): String {
        val section = source.substringAfterLast(" · ", "")
        return if (section in listOf("Direct", "Films", "Séries"))
            source.substringBeforeLast(" · ") + " · " + text(section) else text(source)
    }
    fun path(path: String): String = path.split(" › ").joinToString(" › ", transform = ::text)
}

private val argument = Regex("""\{(\d+)\}""")
internal fun tr(key: String, vararg values: Any): String {
    val format = InterfaceLanguage.text(key)
    return if (values.isEmpty()) format else argument.replace(format) { values[it.groupValues[1].toInt()].toString() }
}
