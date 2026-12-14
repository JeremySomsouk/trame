package app.trame.player

fun main() {
    // 1. Diacritic & ligature folding + multi-token extraction
    check(SearchEngine.fold("  Été à l’Œuvre — 4K+HDR! ") == "ete a l oeuvre 4k+hdr")
    check(SearchEngine.tokens("Marée   bleue 2025") == listOf("maree", "bleue", "2025"))
    check(SearchEngine.ftsQuery("Nolan 2014 4K") == "\"nolan\"* AND \"2014\"* AND \"4k\"*")
    check(SearchEngine.ftsQuery("   ...  ") == null)

    // 2. Language aliases expand localized queries to canonical French facets
    val aliases = mapOf("movies" to listOf("films"), "germany" to listOf("allemagne"))
    check(SearchEngine.ftsQuery("germany 4k", aliases) == "(\"germany\"* OR \"allemagne\"*) AND \"4k\"*")

    // 3. Root discovery filters prioritize 4K/HDR/VOSTFR, genres, decades, and countries without bare meta-roots
    val counts = linkedMapOf(
        "France › Genres › FR - ACTION" to 120,
        "France › Sport › FR - LIGUE 1" to 45,
        "Éditions annoncées › 4K" to 30,
        "Éditions annoncées › VOSTFR" to 18,
        "Genres › Action" to 120,
        "Genres › Science-Fiction" to 60,
        "Années › 2020 › 2025" to 25,
        "Distribution › Acteur A" to 10
    )
    val rootChips = SearchEngine.discoverFilters(counts, currentGroup = "", limit = 8)
    val paths = rootChips.map { it.path }
    check("Éditions annoncées › 4K" in paths)
    check("Éditions annoncées › VOSTFR" in paths)
    check("Genres › Action" in paths)
    check("France" in paths)
    check(paths.none { it == "Genres" || it == "Éditions annoncées" || it.startsWith("Distribution") })

    // 4. Drill-down breadcrumbs and clearsTo stepping
    val franceChips = SearchEngine.discoverFilters(counts, currentGroup = "France", limit = 8)
    check(franceChips.first().active && franceChips.first().path == "France" && franceChips.first().clearsTo == "")
    check(franceChips.any { !it.active && it.path == "France › Genres" && it.count == 120 })
    check(franceChips.any { !it.active && it.path == "France › Sport" && it.count == 45 })

    val deepChips = SearchEngine.discoverFilters(counts, currentGroup = "France › Sport", limit = 8)
    check(deepChips[0].active && deepChips[0].path == "France" && deepChips[0].clearsTo == "France")
    check(deepChips[1].active && deepChips[1].path == "France › Sport" && deepChips[1].clearsTo == "France")
    check(deepChips[2].path == "France › Sport › FR - LIGUE 1")
}
