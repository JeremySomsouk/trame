package app.trame.player

import java.security.MessageDigest
import java.util.Base64

// Bump when a parser or stored row change requires reparsing existing sources.
internal fun catalogDigest(vararg fields: String): MessageDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in listOf("catalog-v14") + fields) {
        val bytes = field.toByteArray()
        digest.update(bytes.size.toString().toByteArray())
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    return digest
}

internal fun MessageDigest.finishKey(): String = Base64.getEncoder().encodeToString(digest())

internal data class SyncMeta(
    val etag: String? = null,
    val lastModified: String? = null,
    val digest: String? = null,
    val originKey: String? = null
)

internal data class CatalogMeta(val list: SyncMeta, val groups: SyncMeta? = null) {
    fun matches(previous: CatalogMeta?): Boolean =
        list.digest != null && list.digest == previous?.list?.digest &&
            if (groups == null) previous?.groups == null
            else groups.digest != null && groups.digest == previous?.groups?.digest
}
