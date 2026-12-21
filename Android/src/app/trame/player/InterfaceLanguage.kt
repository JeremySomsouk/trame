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
            reader.lineSequence()
                .filter { it.isNotBlank() }
                .associate { line ->
                    val row = line.split('\t')
                    row.first() to header.zip(row).toMap()
                }
        }
    }
    fun choose(context: Context, value: String) {
        tag = value
        context.getSharedPreferences("display", 0).edit().putString("interfaceLanguage", value).apply()
    }
    fun context(base: Context): Context = base.createConfigurationContext(Configuration().apply {
        setLocale(InterfaceLanguage.locale)
    })
    fun text(key: String): String = entries[key]?.get(locale.language) ?: key
    fun sourceName(source: String): String {
        val section = source.substringAfterLast(" · ", "")
        return if (section in listOf("Direct", "Films", "Séries"))
            source.substringBeforeLast(" · ") + " · " + text(section) else text(source)
    }
    fun path(path: String): String = path.split(" › ").joinToString(" › ", transform = ::text)

    private val taxonomyKeys = listOf(
        "Années", "Éditions annoncées", "Genres", "Réalisation", "Distribution", "Pays",
        "Plateformes", "Jeunesse et animation", "Documentaires", "Sport", "Versions",
        "France", "Allemagne", "Belgique", "Italie", "Espagne", "États-Unis",
        "Royaume-Uni", "Anglophone", "Grèce", "Québec", "Pays-Bas", "Direct", "Films", "Séries"
    )

    fun searchAliases(): Map<String, List<String>> {
        if (locale.language == "fr") return emptyMap()
        val map = mutableMapOf<String, MutableList<String>>()
        for (canonical in taxonomyKeys) {
            val localized = SearchEngine.fold(text(canonical))
            val target = SearchEngine.fold(canonical)
            if (localized.isNotEmpty() && localized != target) {
                for (token in localized.split(' ')) {
                    if (token.length >= 3) map.getOrPut(token) { mutableListOf() }.add(target)
                }
            }
        }
        return map
    }
}

private val argument = Regex("""\{(\d+)\}""")
internal fun tr(key: String, vararg values: Any): String {
    val format = InterfaceLanguage.text(key)
    return if (values.isEmpty()) format else argument.replace(format) { values[it.groupValues[1].toInt()].toString() }
}
