package app.trame.player

import java.awt.Color as AwtColor
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    // 1. Semantic version comparison tests
    check(AppUpdater.isNewer("0.6.0", "0.5.3"))
    check(AppUpdater.isNewer("v0.6.0", "0.5.3"))
    check(AppUpdater.isNewer("0.10.0", "0.9.9"))
    check(AppUpdater.isNewer("1.0.0", "0.99.99"))
    check(!AppUpdater.isNewer("0.6.0", "0.6.0"))
    check(!AppUpdater.isNewer("0.5.3", "0.6.0"))
    check(!AppUpdater.isNewer("v0.6.0-rc1", "0.6.0"))

    // 2. QR Code matrix structural tests across payload sizes (Versions 1 to 6)
    val urls = listOf(
        "http://192.168.1.42:54321/?t=a1b2c3d4e5f6",
        "http://10.0.0.5:8080/?t=deadbeef0123",
        "https://github.com/JeremySomsouk/trame/releases/tag/v0.6.0",
        "http://192.168.100.254:65535/?t=001122334455&extra=" + "x".repeat(60)
    )
    for (u in urls) {
        val matrix = QrCode.encode(u)
        val n = matrix.size
        check(n >= 21 && (n - 21) % 4 == 0) { "Invalid QR size $n" }
        // Top-left, top-right, bottom-left finder corners must be dark
        check(matrix[0][0] && matrix[0][6] && matrix[6][0] && matrix[6][6] && matrix[3][3])
        check(matrix[0][n - 7] && matrix[0][n - 1] && matrix[3][n - 4])
        check(matrix[n - 7][0] && matrix[n - 1][0] && matrix[n - 4][3])
        // Dark module at (x=8, y=n-8)
        check(matrix[n - 8][8])
    }

    // Optional PNG dump for optical scanner verification
    if (args.size >= 2) {
        val payload = args[0]
        val outPath = args[1]
        val m = QrCode.encode(payload)
        val quiet = 4
        val scale = 8
        val total = (m.size + quiet * 2) * scale
        val img = BufferedImage(total, total, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = AwtColor.WHITE
        g.fillRect(0, 0, total, total)
        g.color = AwtColor.BLACK
        for (y in m.indices) {
            for (x in m.indices) {
                if (m[y][x]) {
                    g.fillRect((x + quiet) * scale, (y + quiet) * scale, scale, scale)
                }
            }
        }
        g.dispose()
        ImageIO.write(img, "PNG", File(outPath))
    }
}
