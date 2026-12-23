package app.trame.player

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class BackupSource(val uri: String, val name: String, val kind: String)

internal data class BackupProgress(val url: String, val positionMs: Long, val durationMs: Long)

internal data class BackupEpisodeProgress(
    val seriesUrl: String,
    val episodeUrl: String,
    val episodeTitle: String,
    val season: Long,
    val episodeNum: Int,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean
)

internal data class BackupSeriesTrack(
    val seriesUrl: String,
    val audioLang: String?,
    val subtitleLang: String?
)

internal data class BackupPreferences(
    val language: String? = null,
    val preferredAudio: String? = null,
    val preferredSubtitle: String? = null,
    val subtitleSize: String? = null,
    val networkBuffer: String? = null,
    val hwDecoder: String? = null,
    val sortOrder: String? = null,
    val tvGridMode: Boolean? = null
)

internal data class BackupPayload(
    val sources: List<BackupSource>,
    val favorites: List<String>,
    val recent: List<String>,
    val progress: List<BackupProgress>,
    val preferences: BackupPreferences,
    val episodeProgress: List<BackupEpisodeProgress> = emptyList(),
    val seriesTracks: List<BackupSeriesTrack> = emptyList()
)

internal object Vault {
    private const val KEYSTORE_ALIAS = "trame_local_vault_v1"
    private const val LOCAL_PREFIX = "enc:v1:"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun encryptEnvelope(plaintext: ByteArray, passphrase: String): String {
        require(passphrase.isNotEmpty())
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val combined = cipher.doFinal(plaintext)
        val encoder = Base64.getEncoder()
        return """{"v":1,"salt":"${encoder.encodeToString(salt)}","iv":"${encoder.encodeToString(iv)}","data":"${encoder.encodeToString(combined)}"}"""
    }

    fun decryptEnvelope(envelopeJson: String, passphrase: String): ByteArray {
        require(passphrase.isNotEmpty())
        val versionMatch = Regex(""""v"\s*:\s*(\d+)""").find(envelopeJson)?.groupValues?.get(1)?.toIntOrNull()
        require(versionMatch == 1 || versionMatch == 2) { "Unsupported backup version" }
        fun field(name: String): ByteArray {
            val raw = Regex(""""$name"\s*:\s*"([^"]+)"""").find(envelopeJson)?.groupValues?.get(1)
                ?: throw IllegalArgumentException("Missing $name")
            return Base64.getDecoder().decode(raw.replace("\\/", "/"))
        }
        val salt = field("salt")
        val iv = field("iv")
        val data = field("data")
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(data)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun encryptBackup(payload: BackupPayload, passphrase: String): ByteArray {
        val root = org.json.JSONObject().apply {
            put("v", 2)
            put("sources", org.json.JSONArray().apply {
                for (s in payload.sources) {
                    put(org.json.JSONObject().apply {
                        put("uri", s.uri)
                        put("name", s.name)
                        put("kind", s.kind)
                    })
                }
            })
            put("favorites", org.json.JSONArray(payload.favorites.map { XtreamUrl.redact(it) }))
            put("recent", org.json.JSONArray(payload.recent.map { XtreamUrl.redact(it) }))
            put("progress", org.json.JSONArray().apply {
                for (p in payload.progress) {
                    put(org.json.JSONObject().apply {
                        put("url", XtreamUrl.redact(p.url))
                        put("positionMs", p.positionMs)
                        put("durationMs", p.durationMs)
                    })
                }
            })
            put("episodeProgress", org.json.JSONArray().apply {
                for (ep in payload.episodeProgress) {
                    put(org.json.JSONObject().apply {
                        put("seriesUrl", XtreamUrl.redact(ep.seriesUrl))
                        put("episodeUrl", XtreamUrl.redact(ep.episodeUrl))
                        put("episodeTitle", ep.episodeTitle)
                        put("season", ep.season)
                        put("episodeNum", ep.episodeNum)
                        put("positionMs", ep.positionMs)
                        put("durationMs", ep.durationMs)
                        put("watched", ep.watched)
                    })
                }
            })
            put("seriesTracks", org.json.JSONArray().apply {
                for (st in payload.seriesTracks) {
                    put(org.json.JSONObject().apply {
                        put("seriesUrl", XtreamUrl.redact(st.seriesUrl))
                        st.audioLang?.let { put("audioLang", it) }
                        st.subtitleLang?.let { put("subtitleLang", it) }
                    })
                }
            })
            put("preferences", org.json.JSONObject().apply {
                payload.preferences.language?.let { put("language", it) }
                payload.preferences.preferredAudio?.let { put("preferredAudio", it) }
                payload.preferences.preferredSubtitle?.let { put("preferredSubtitle", it) }
                payload.preferences.subtitleSize?.let { put("subtitleSize", it) }
                payload.preferences.networkBuffer?.let { put("networkBuffer", it) }
                payload.preferences.hwDecoder?.let { put("hwDecoder", it) }
                payload.preferences.sortOrder?.let { put("sortOrder", it) }
                payload.preferences.tvGridMode?.let { put("tvGridMode", it) }
            })
        }
        return encryptEnvelope(root.toString().toByteArray(StandardCharsets.UTF_8), passphrase)
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun decryptBackup(data: ByteArray, passphrase: String): BackupPayload {
        val json = String(decryptEnvelope(String(data, StandardCharsets.UTF_8), passphrase), StandardCharsets.UTF_8)
        val root = org.json.JSONObject(json)
        val sourcesArr = root.optJSONArray("sources") ?: org.json.JSONArray()
        val sources = buildList {
            for (i in 0 until sourcesArr.length()) {
                val obj = sourcesArr.getJSONObject(i)
                add(BackupSource(obj.getString("uri"), obj.getString("name"), obj.getString("kind")))
            }
        }
        val favArr = root.optJSONArray("favorites") ?: org.json.JSONArray()
        val favorites = buildList { for (i in 0 until favArr.length()) add(XtreamUrl.redact(favArr.getString(i))) }
        val recArr = root.optJSONArray("recent") ?: org.json.JSONArray()
        val recent = buildList { for (i in 0 until recArr.length()) add(XtreamUrl.redact(recArr.getString(i))) }
        val progArr = root.optJSONArray("progress") ?: org.json.JSONArray()
        val progress = buildList {
            for (i in 0 until progArr.length()) {
                val obj = progArr.getJSONObject(i)
                add(BackupProgress(XtreamUrl.redact(obj.getString("url")), obj.getLong("positionMs"), obj.getLong("durationMs")))
            }
        }
        val epArr = root.optJSONArray("episodeProgress") ?: org.json.JSONArray()
        val episodeProgress = buildList {
            for (i in 0 until epArr.length()) {
                val obj = epArr.getJSONObject(i)
                add(
                    BackupEpisodeProgress(
                        seriesUrl = XtreamUrl.redact(obj.getString("seriesUrl")),
                        episodeUrl = XtreamUrl.redact(obj.getString("episodeUrl")),
                        episodeTitle = obj.optString("episodeTitle", ""),
                        season = obj.optLong("season", 0L),
                        episodeNum = obj.optInt("episodeNum", 0),
                        positionMs = obj.optLong("positionMs", 0L),
                        durationMs = obj.optLong("durationMs", 0L),
                        watched = obj.optBoolean("watched", false)
                    )
                )
            }
        }
        val trackArr = root.optJSONArray("seriesTracks") ?: org.json.JSONArray()
        val seriesTracks = buildList {
            for (i in 0 until trackArr.length()) {
                val obj = trackArr.getJSONObject(i)
                add(
                    BackupSeriesTrack(
                        seriesUrl = XtreamUrl.redact(obj.getString("seriesUrl")),
                        audioLang = obj.optString("audioLang").takeIf { it.isNotEmpty() },
                        subtitleLang = obj.optString("subtitleLang").takeIf { it.isNotEmpty() }
                    )
                )
            }
        }
        val prefObj = root.optJSONObject("preferences")
        val prefs = BackupPreferences(
            language = prefObj?.optString("language")?.takeIf { it.isNotEmpty() },
            preferredAudio = prefObj?.optString("preferredAudio")?.takeIf { it.isNotEmpty() },
            preferredSubtitle = prefObj?.optString("preferredSubtitle")?.takeIf { it.isNotEmpty() },
            subtitleSize = prefObj?.optString("subtitleSize")?.takeIf { it.isNotEmpty() },
            networkBuffer = prefObj?.optString("networkBuffer")?.takeIf { it.isNotEmpty() },
            hwDecoder = prefObj?.optString("hwDecoder")?.takeIf { it.isNotEmpty() },
            sortOrder = prefObj?.optString("sortOrder")?.takeIf { it.isNotEmpty() },
            tvGridMode = if (prefObj != null && prefObj.has("tvGridMode")) prefObj.optBoolean("tvGridMode") else null
        )
        return BackupPayload(sources, favorites, recent, progress, prefs, episodeProgress, seriesTracks)
    }

    private val localCache = ConcurrentHashMap<String, String>()
    @Volatile private var cachedLocalKey: SecretKey? = null

    fun protectLocal(value: String): String {
        if (value.startsWith(LOCAL_PREFIX)) return value
        return try {
            val key = localKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            val token = LOCAL_PREFIX + Base64.getEncoder().encodeToString(combined)
            localCache[token] = value
            token
        } catch (_: Exception) {
            value
        }
    }

    fun unprotectLocal(value: String): String {
        if (!value.startsWith(LOCAL_PREFIX)) return value
        localCache[value]?.let { return it }
        return try {
            val raw = Base64.getDecoder().decode(value.removePrefix(LOCAL_PREFIX))
            val ivLen = raw[0].toInt() and 0xFF
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, localKey(), GCMParameterSpec(TAG_BITS, iv))
            val plain = String(cipher.doFinal(raw, 1 + ivLen, raw.size - 1 - ivLen), StandardCharsets.UTF_8)
            localCache[value] = plain
            plain
        } catch (_: Exception) {
            value
        }
    }

    private fun localKey(): SecretKey {
        cachedLocalKey?.let { return it }
        synchronized(this) {
            cachedLocalKey?.let { return it }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let {
                cachedLocalKey = it
                return it
            }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_BITS)
                    .build()
            )
            return generator.generateKey().also { cachedLocalKey = it }
        }
    }
}
