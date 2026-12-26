package app.trame.player

fun main() {
    fun endpoint(origin: String, vararg chunks: String): SyncMeta {
        val key = catalogDigest(origin).finishKey()
        val hash = catalogDigest(key)
        chunks.forEach { hash.update(it.toByteArray()) }
        return SyncMeta(digest = hash.finishKey(), originKey = key)
    }

    val streams = endpoint("list", "abc", "def")
    val names = endpoint("groups", "News")
    val pair = CatalogMeta(streams, names)
    check(pair.matches(CatalogMeta(endpoint("list", "abcdef").copy(etag = "changed"), names)))
    check(!pair.matches(pair.copy(groups = endpoint("groups", "Sports"))))
    check(!pair.matches(pair.copy(list = endpoint("list", "abcdefg"))))
    check(!pair.matches(pair.copy(list = endpoint("redirect", "abcdef"))))
    check(!pair.matches(pair.copy(groups = null)))
    check(!pair.matches(null))
    check(!CatalogMeta(SyncMeta()).matches(CatalogMeta(SyncMeta())))
    check(CatalogMeta(streams).matches(CatalogMeta(streams.copy(lastModified = "new"))))
    check(catalogDigest("ab", "c").finishKey() != catalogDigest("a", "bc").finishKey())
}
