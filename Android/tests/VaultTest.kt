package app.trame.player

import java.nio.charset.StandardCharsets

fun main() {
    val sample = """{"v":1,"sources":[{"uri":"https://example.test/list.m3u","name":"Test","kind":"playlist"}],"favorites":["a"],"recent":["a"],"progress":[{"url":"a","positionMs":45000,"durationMs":120000}],"preferences":{"language":"fr","preferredAudio":"fr","preferredSubtitle":"off"}}"""
    val passphrase = "trame-secret-passphrase"
    val envelope = Vault.encryptEnvelope(sample.toByteArray(StandardCharsets.UTF_8), passphrase)
    check(envelope.contains("\"v\":1"))
    check(!envelope.contains("example.test"))

    val decrypted = String(Vault.decryptEnvelope(envelope, passphrase), StandardCharsets.UTF_8)
    check(decrypted == sample)

    // Verify compatibility with JSONEncoder escaped forward slashes if present
    val escapedEnvelope = envelope.replace("/", "\\/")
    val decryptedEscaped = String(Vault.decryptEnvelope(escapedEnvelope, passphrase), StandardCharsets.UTF_8)
    check(decryptedEscaped == sample)

    var failed = false
    try {
        Vault.decryptEnvelope(envelope, "wrong-password")
    } catch (_: Exception) {
        failed = true
    }
    check(failed)
}
