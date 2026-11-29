package suwayomi.tachidesk.server.user

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PBKDF2-HMAC-SHA256. New hashes are stored as `pbkdf2_sha256$<iterations>$<base64 hash>`, so the cost can be raised
 * later; a plain base64 hash is an older one with [LEGACY_ITERATIONS] and is replaced on the next successful login
 * (see [needsRehash]).
 */
object PasswordHasher {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    // OWASP password storage cheat sheet: 600,000 for PBKDF2-HMAC-SHA256
    const val ITERATIONS = 600_000
    private const val LEGACY_ITERATIONS = 12_000
    private const val KEY_LENGTH = 256
    private const val SALT_LENGTH = 16
    private const val PREFIX = "pbkdf2_sha256$"

    private val random = SecureRandom()

    fun generateSalt(): String {
        val salt = ByteArray(SALT_LENGTH)
        random.nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    private fun derive(
        password: String,
        salt: String,
        iterations: Int,
    ): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt), iterations, KEY_LENGTH)
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hashPassword(
        password: String,
        salt: String,
    ): String = PREFIX + ITERATIONS + "$" + Base64.getEncoder().encodeToString(derive(password, salt, ITERATIONS))

    fun verifyPassword(
        password: String,
        salt: String,
        expectedHash: String,
    ): Boolean {
        val (iterations, encoded) =
            if (expectedHash.startsWith(PREFIX)) {
                val parts = expectedHash.removePrefix(PREFIX).split('$', limit = 2)
                val count = parts.firstOrNull()?.toIntOrNull() ?: return false
                if (parts.size != 2 || count < 1) return false
                count to parts[1]
            } else {
                LEGACY_ITERATIONS to expectedHash
            }
        val expected = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return false
        return MessageDigest.isEqual(derive(password, salt, iterations), expected)
    }

    fun needsRehash(hash: String): Boolean = !hash.startsWith("$PREFIX$ITERATIONS$")
}
