package app.trame.player

import android.net.Uri
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal sealed class RemoteSetupPayload {
    data class Xtream(
        val serverUrl: String,
        val username: String,
        val password: String,
        val section: String // "all", "live", "movies", "series"
    ) : RemoteSetupPayload()

    data class Playlist(
        val url: String,
        val name: String
    ) : RemoteSetupPayload()
}

/**
 * Lightweight local-network HTTP server allowing a phone browser (via QR code)
 * to send Xtream or M3U credentials directly to Trame on Android TV.
 */
internal class RemoteSetupServer(
    private val onConfigured: (RemoteSetupPayload) -> Unit
) {
    private val token: String = ByteArray(6).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    private val completed = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null
    @Volatile
    private var running = false

    val url: String
        get() = serverUrl

    private var serverUrl: String = ""

    fun start(): String? {
        val ip = findLocalIpv4() ?: return null
        val sock = ServerSocket(0)
        serverSocket = sock
        serverUrl = "http://$ip:${sock.localPort}/?t=$token"
        val workers = Executors.newFixedThreadPool(4)
        pool = workers
        running = true
        acceptThread = Thread({
            while (running) {
                val client = try {
                    sock.accept()
                } catch (_: Exception) {
                    break
                }
                try {
                    workers.execute { runCatching { handleClient(client) }.onFailure { runCatching { client.close() } } }
                } catch (_: Exception) {
                    runCatching { client.close() }
                }
            }
        }, "trame-setup-server").apply {
            isDaemon = true
            start()
        }
        return serverUrl
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        pool?.shutdownNow()
        pool = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var state = 0
            while (headerBytes.size() < 16_384) {
                val b = input.read()
                if (b == -1) break
                headerBytes.write(b)
                state = when {
                    b == '\r'.code && (state == 0 || state == 2) -> state + 1
                    b == '\n'.code && (state == 1 || state == 3) -> state + 1
                    else -> 0
                }
                if (state == 4) break
            }
            val headerText = headerBytes.toString(Charsets.UTF_8.name())
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(" ") ?: return
            if (requestLine.size < 2) return
            val method = requestLine[0]
            val target = requestLine[1]
            val uri = Uri.parse("http://localhost$target")
            if (uri.path == "/favicon.ico") {
                sendResponse(output, 204, "No Content", "text/plain; charset=utf-8", "")
                return
            }
            val queryToken = uri.getQueryParameter("t")

            if (queryToken != token || completed.get()) {
                sendHtml(
                    output,
                    403,
                    "Forbidden",
                    renderMessagePage("Trame", tr("Session expirée. Scannez à nouveau le QR code affiché à l’écran."), error = true)
                )
                return
            }

            if (method == "GET") {
                sendHtml(output, 200, "OK", renderFormPage(token))
                return
            }

            if (method == "POST" && uri.path == "/configure") {
                val contentLength = lines.drop(1)
                    .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(":")?.trim()?.toIntOrNull()?.coerceIn(0, 32_768) ?: 0
                val bodyBuf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(bodyBuf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                val params = try {
                    parseForm(String(bodyBuf, 0, read, Charsets.UTF_8))
                } catch (_: Exception) {
                    sendHtml(output, 400, "Bad Request", renderMessagePage("Trame", tr("Adresse HTTP ou HTTPS requise"), error = true))
                    return
                }
                val kind = params["kind"].orEmpty()
                val payload = when (kind) {
                    "xtream" -> {
                        val server = normalizeHttpUrl(params["server"].orEmpty())
                        val user = params["username"].orEmpty().trim()
                        val pass = params["password"].orEmpty()
                        val section = params["section"].orEmpty().takeIf { it in setOf("all", "live", "movies", "series") } ?: "all"
                        if (!Catalog.web(Uri.parse(server)) || user.isEmpty() || pass.isEmpty()) null
                        else RemoteSetupPayload.Xtream(server, user, pass, section)
                    }
                    "playlist" -> {
                        val playlistUrl = normalizeHttpUrl(params["playlist_url"].orEmpty())
                        val playlistName = params["playlist_name"].orEmpty().trim()
                        if (!Catalog.web(Uri.parse(playlistUrl))) null
                        else RemoteSetupPayload.Playlist(playlistUrl, playlistName)
                    }
                    else -> null
                }
                if (payload == null) {
                    sendHtml(
                        output,
                        400,
                        "Bad Request",
                        renderMessagePage("Trame", tr("Vérifiez le fichier, la connexion ou les identifiants."), error = true)
                    )
                    return
                }
                if (!completed.compareAndSet(false, true)) {
                    sendHtml(
                        output,
                        200,
                        "OK",
                        renderMessagePage(tr("Envoyé à Trame"), tr("Votre appareil importe la source. Vous pouvez fermer cette page."), error = false)
                    )
                    return
                }
                sendHtml(
                    output,
                    200,
                    "OK",
                    renderMessagePage(tr("Envoyé à Trame"), tr("Votre appareil importe la source. Vous pouvez fermer cette page."), error = false)
                )
                onConfigured(payload)
                return
            }

            sendHtml(output, 404, "Not Found", renderMessagePage("404", "Not Found", error = true))
        }
    }

    private fun normalizeHttpUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun parseForm(body: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (body.isEmpty()) return result
        for (pair in body.split("&")) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            result[k] = v
        }
        return result
    }

    private fun sendHtml(out: OutputStream, status: Int, reason: String, html: String) =
        sendResponse(out, status, reason, "text/html; charset=utf-8", html)

    private fun sendResponse(out: OutputStream, status: Int, reason: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(headers)
        out.write(bytes)
        out.flush()
    }

    /**
     * Prefers physical Wi-Fi / Ethernet LAN IPv4 addresses over VPN (`tun`/`wg`/`ppp`) or cellular (`rmnet`) interfaces
     * so phones on the local Wi-Fi can always reach the TV box even when a VPN is active.
     */
    internal fun findLocalIpv4(): String? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        var bestHost: String? = null
        var bestScore = Int.MIN_VALUE
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!runCatching { iface.isUp && !iface.isLoopback && !iface.isVirtual }.getOrDefault(false)) continue
            val name = iface.name.orEmpty().lowercase(Locale.ROOT)
            if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp") ||
                name.startsWith("wg") || name.startsWith("dummy") || name.startsWith("rmnet") ||
                name.startsWith("ccmni") || name.startsWith("pdp")
            ) continue
            val ifaceBonus = when {
                name.startsWith("eth") || name.startsWith("en") -> 30
                name.startsWith("wlan") || name.startsWith("wl") -> 25
                else -> 10
            }
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    val host = addr.hostAddress ?: continue
                    val score = ifaceBonus + (if (addr.isSiteLocalAddress) 50 else 0) +
                        (if (host.startsWith("192.168.")) 5 else 0)
                    if (score > bestScore) {
                        bestScore = score
                        bestHost = host
                    }
                }
            }
        }
        return bestHost
    }

    private fun esc(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    private fun renderFormPage(t: String): String {
        val lang = esc(InterfaceLanguage.locale.language.ifEmpty { "fr" })
        val safeToken = esc(t)
        return """
        <!doctype html>
        <html lang="$lang">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>Trame</title>
          <style>
            :root { color-scheme: dark; }
            * { box-sizing: border-box; }
            body {
              margin: 0; padding: 24px 16px 40px;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: #101113; color: #f6f3f0;
              display: flex; justify-content: center;
            }
            .card {
              width: 100%; max-width: 440px;
              background: #1a1b1f; border: 1px solid rgba(255,255,255,0.12);
              border-radius: 18px; padding: 24px 20px;
              box-shadow: 0 12px 32px rgba(0,0,0,0.45);
            }
            h1 { margin: 0 0 6px; font-size: 24px; letter-spacing: -0.03em; }
            .sub { margin: 0 0 20px; color: #b8b7be; font-size: 14px; line-height: 1.45; }
            .tabs { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-bottom: 20px; }
            .tab {
              padding: 12px; border-radius: 12px; border: 1px solid rgba(255,255,255,0.12);
              background: #141519; color: #b8b7be; font-weight: 600; font-size: 14px; cursor: pointer;
            }
            .tab.active { background: rgba(255,150,122,0.16); color: #ff967a; border-color: #ff967a; }
            label { display: block; font-size: 13px; font-weight: 600; color: #b8b7be; margin: 0 0 6px; }
            input, select {
              width: 100%; padding: 13px 14px; margin-bottom: 14px;
              border-radius: 12px; border: 1px solid rgba(255,255,255,0.16);
              background: #101113; color: #f6f3f0; font-size: 16px; outline: none;
            }
            input:focus, select:focus { border-color: #ff967a; }
            button.submit {
              width: 100%; padding: 14px; margin-top: 6px;
              border: 0; border-radius: 12px; cursor: pointer;
              background: linear-gradient(135deg, #ffb199, #ff967a, #e65f3e);
              color: #101113; font-size: 16px; font-weight: 700;
            }
            .note { margin-top: 16px; font-size: 12px; color: #8c8b92; line-height: 1.45; }
            .hidden { display: none; }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>Trame</h1>
            <p class="sub">${esc(tr("Ajouter une source"))}</p>
            <div class="tabs">
              <button type="button" id="tab-xtream" class="tab active" onclick="showTab('xtream')">${esc(tr("Compte Xtream"))}</button>
              <button type="button" id="tab-m3u" class="tab" onclick="showTab('playlist')">${esc(tr("Playlist M3U"))}</button>
            </div>
            <form method="post" action="/configure?t=$safeToken" id="form-xtream" onsubmit="normalizeUrl('server')">
              <input type="hidden" name="kind" value="xtream">
              <label for="server">${esc(tr("Adresse du serveur"))}</label>
              <input id="server" name="server" type="text" inputmode="url" required placeholder="http://provider.example:8080" autocomplete="off" autocapitalize="off" spellcheck="false">
              <label for="username">${esc(tr("Identifiant"))}</label>
              <input id="username" name="username" type="text" required placeholder="${esc(tr("Identifiant"))}" autocomplete="off" autocapitalize="off" spellcheck="false">
              <label for="password">${esc(tr("Mot de passe"))}</label>
              <input id="password" name="password" type="password" required placeholder="${esc(tr("Mot de passe"))}" autocomplete="off">
              <label for="section">${esc(tr("Catalogue"))}</label>
              <select id="section" name="section">
                <option value="all">${esc(tr("Tout le catalogue"))}</option>
                <option value="live">${esc(tr("Direct"))}</option>
                <option value="movies">${esc(tr("Films"))}</option>
                <option value="series">${esc(tr("Séries"))}</option>
              </select>
              <button class="submit" type="submit">${esc(tr("Envoyer au téléviseur"))}</button>
            </form>
            <form method="post" action="/configure?t=$safeToken" id="form-playlist" class="hidden" onsubmit="normalizeUrl('playlist_url')">
              <input type="hidden" name="kind" value="playlist">
              <label for="playlist_url">${esc(tr("Adresse de la playlist"))}</label>
              <input id="playlist_url" name="playlist_url" type="text" inputmode="url" required placeholder="https://example.com/playlist.m3u" autocomplete="off" autocapitalize="off" spellcheck="false">
              <label for="playlist_name">${esc(tr("Nom de la playlist (facultatif)"))}</label>
              <input id="playlist_name" name="playlist_name" type="text" placeholder="Playlist">
              <button class="submit" type="submit">${esc(tr("Envoyer au téléviseur"))}</button>
            </form>
            <p class="note">${esc(tr("Les adresses et identifiants sont conservés dans la bibliothèque de cet appareil. En HTTP, ils circulent en clair."))}</p>
          </div>
          <script>
            function showTab(kind) {
              document.getElementById('form-xtream').classList.toggle('hidden', kind !== 'xtream');
              document.getElementById('form-playlist').classList.toggle('hidden', kind !== 'playlist');
              document.getElementById('tab-xtream').classList.toggle('active', kind === 'xtream');
              document.getElementById('tab-m3u').classList.toggle('active', kind === 'playlist');
            }
            function normalizeUrl(id) {
              var el = document.getElementById(id);
              if (!el) return;
              var v = (el.value || '').trim();
              if (v && !/^https?:\/\//i.test(v)) el.value = 'http://' + v;
            }
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    private fun renderMessagePage(title: String, message: String, error: Boolean): String = """
        <!doctype html>
        <html lang="${esc(InterfaceLanguage.locale.language.ifEmpty { "fr" })}">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>Trame · ${esc(title)}</title>
          <style>
            body {
              margin: 0; padding: 32px 16px;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: #101113; color: #f6f3f0;
              display: flex; justify-content: center;
            }
            .card {
              width: 100%; max-width: 420px; background: #1a1b1f;
              border: 1px solid ${if (error) "rgba(255,100,100,0.4)" else "rgba(255,150,122,0.45)"};
              border-radius: 18px; padding: 28px 22px; text-align: center;
            }
            h1 { margin: 0 0 10px; font-size: 22px; color: ${if (error) "#ff7b7b" else "#ff967a"}; }
            p { margin: 0; color: #b8b7be; font-size: 15px; line-height: 1.5; }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>${esc(title)}</h1>
            <p>${esc(message)}</p>
          </div>
        </body>
        </html>
    """.trimIndent()
}
