package app.trame.player

internal interface MediaSink {
    fun reset()
    fun item(
        url: String,
        title: String,
        group: String,
        category: Int,
        opensEpisodes: Boolean,
        poster: String?,
        facets: String,
        plot: String? = null,
        added: Long = 0L,
        rating: Float = 0f,
        year: Int = 0,
        tvgId: String? = null
    )
    fun batch(
        urls: Array<String>,
        titles: Array<String>,
        groups: Array<String>,
        posters: Array<String?>,
        facets: Array<String>,
        plots: Array<String?>,
        tvgIds: Array<String?>,
        catFlags: IntArray,
        years: IntArray,
        added: LongArray,
        ratings: FloatArray,
        count: Int
    ) {
        for (i in 0 until count) {
            val cf = catFlags[i]
            item(
                urls[i],
                titles[i],
                groups[i],
                cf and 0xFF,
                (cf and 0x100) != 0,
                posters[i],
                facets[i],
                plots[i],
                added[i],
                ratings[i],
                years[i],
                tvgIds[i]
            )
        }
    }
}

internal object NativeCore {
    init { System.loadLibrary("trame_core") }

    external fun catalogFormats(label: String): String
    external fun catalogGroup(label: String): String
    external fun legacyCategory(address: String): Int
    external fun login(server: String, user: String, password: String, section: String): String
    external fun endpoints(login: String): String
    external fun playlist(origin: String, name: String, input: Int, sink: MediaSink)
    external fun catalog(login: String, streams: Int, groups: Int, sink: MediaSink)
    external fun episodes(endpoint: String, input: Int): String
}
