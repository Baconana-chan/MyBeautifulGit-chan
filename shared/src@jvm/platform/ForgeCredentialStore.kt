package org.baconana.mybeautifulgit_chan.platform

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted-at-rest tokens for provider accounts.
 *
 * One AEAD payload holds all entries, keyed by [ForgeConnection.credentialKey]
 * (`provider/host/connectionId`). Metadata and tokens live in separate files:
 * `forge-connections.properties` never contains a secret, and removing an
 * account removes its token here without touching Git credentials.
 *
 * This is local encryption with an owner-only key file, like [CredentialStore],
 * not an OS keychain.
 */
class ForgeCredentialStore(
    private val file: Path = AppPaths.forgeCredentialsFile(),
    private val keyFile: Path = AppPaths.forgeCredentialKeyFile(),
) {
    private val random = SecureRandom()

    @Synchronized
    fun token(credentialKey: String): String? = readAll()[credentialKey.trim()]

    @Synchronized
    fun keys(): Set<String> = readAll().keys

    @Synchronized
    fun put(credentialKey: String, token: String) {
        val key = credentialKey.trim()
        require(validKey(key)) { "Invalid credential key" }
        val cleanToken = token.trim()
        require(validToken(cleanToken)) { "Invalid provider token" }
        val entries = readAll().toMutableMap()
        entries[key] = cleanToken
        writeAll(entries)
    }

    @Synchronized
    fun remove(credentialKey: String): Boolean {
        val key = credentialKey.trim()
        val entries = readAll()
        if (key.isEmpty() || key !in entries) return false
        writeAll(entries - key)
        return true
    }

    @Synchronized
    fun clear() {
        Files.deleteIfExists(file)
        Files.deleteIfExists(keyFile)
    }

    private fun readAll(): Map<String, String> {
        tightenPermissions()
        if (!Files.isRegularFile(file)) return emptyMap()
        return runCatching {
            val payload = Base64.getDecoder().decode(Files.readString(file).trim())
            val plain = open(payload) ?: return emptyMap()
            val properties = Properties()
            ByteArrayInputStream(plain).use(properties::load)
            properties.stringPropertyNames().associateWith { properties.getProperty(it) }
        }.getOrElse { emptyMap() }
    }

    private fun writeAll(entries: Map<String, String>) {
        if (entries.isEmpty()) {
            Files.deleteIfExists(file)
            Files.deleteIfExists(keyFile)
            return
        }
        val key = loadKey() ?: generateKey()
        val properties = Properties()
        entries.forEach { (name, value) -> properties.setProperty(name, value) }
        val plain = ByteArrayOutputStream().use { output ->
            properties.store(output, "MyBeautifulGit-chan provider credentials")
            output.toByteArray()
        }
        val payload = seal(plain, key)
        // Write the key first: a payload that cannot be decrypted is worse than no payload.
        writeAtomic(keyFile, Base64.getEncoder().encodeToString(key))
        writeAtomic(file, Base64.getEncoder().encodeToString(payload))
    }

    private fun seal(plain: ByteArray, key: ByteArray): ByteArray {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plain)
        return MAGIC + byteArrayOf(FORMAT_VERSION, iv.size.toByte()) + iv + encrypted
    }

    private fun open(payload: ByteArray): ByteArray? {
        if (payload.size < MAGIC.size + 3) return null
        if (!payload.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        if (payload[MAGIC.size].toInt() != FORMAT_VERSION.toInt()) return null
        val ivLength = payload[MAGIC.size + 1].toInt() and 0xff
        val cipherStart = MAGIC.size + 2 + ivLength
        if (ivLength !in 12..32 || cipherStart >= payload.size) return null
        val key = loadKey() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, payload.copyOfRange(MAGIC.size + 2, cipherStart)),
        )
        return cipher.doFinal(payload.copyOfRange(cipherStart, payload.size))
    }

    private fun loadKey(): ByteArray? {
        keyFile.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        if (!Files.isRegularFile(keyFile)) return null
        OwnerOnlyPermissions.restrictFile(keyFile)
        return runCatching {
            Base64.getDecoder().decode(Files.readString(keyFile).trim())
        }.getOrNull()?.takeIf { it.size == 32 }
    }

    private fun generateKey(): ByteArray = ByteArray(32).also(random::nextBytes)

    private fun tightenPermissions() {
        file.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        keyFile.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        if (Files.isRegularFile(file)) OwnerOnlyPermissions.restrictFile(file)
        if (Files.isRegularFile(keyFile)) OwnerOnlyPermissions.restrictFile(keyFile)
    }

    private fun writeAtomic(path: Path, text: String) {
        val parent = path.parent ?: return
        Files.createDirectories(parent)
        OwnerOnlyPermissions.restrictDirectory(parent)
        val temp = Files.createTempFile(parent, "forge-credential-", ".tmp")
        try {
            Files.writeString(temp, text)
            OwnerOnlyPermissions.restrictFile(temp)
            runCatching {
                Files.move(
                    temp,
                    path,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.getOrElse {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
            }
            OwnerOnlyPermissions.restrictFile(path)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun validKey(value: String): Boolean =
        value.isNotEmpty() &&
            value.length <= MAX_KEY_CHARS &&
            value.none { it.isWhitespace() || it.isISOControl() }

    private fun validToken(value: String): Boolean =
        value.isNotEmpty() &&
            value.length <= MAX_TOKEN_CHARS &&
            value.none { it == '\n' || it == '\r' || it.isISOControl() }

    private companion object {
        val MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte())
        const val FORMAT_VERSION: Byte = 1
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val MAX_KEY_CHARS = 240
        const val MAX_TOKEN_CHARS = 8_192
    }
}
