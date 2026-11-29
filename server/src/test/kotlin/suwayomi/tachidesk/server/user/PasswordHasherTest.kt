package suwayomi.tachidesk.server.user

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class PasswordHasherTest {
    private val salt = PasswordHasher.generateSalt()

    @Test
    fun `a new hash carries its iteration count and verifies`() {
        val hash = PasswordHasher.hashPassword("correct horse", salt)
        assertTrue(hash.startsWith("pbkdf2_sha256\$${PasswordHasher.ITERATIONS}\$"))
        assertTrue(PasswordHasher.verifyPassword("correct horse", salt, hash))
        assertFalse(PasswordHasher.verifyPassword("wrong horse", salt, hash))
        assertFalse(PasswordHasher.needsRehash(hash))
    }

    @Test
    fun `an old hash still verifies and is marked for an upgrade`() {
        val legacy =
            SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec("old password".toCharArray(), Base64.getDecoder().decode(salt), 12_000, 256))
                .encoded
                .let { Base64.getEncoder().encodeToString(it) }
        assertTrue(PasswordHasher.verifyPassword("old password", salt, legacy))
        assertFalse(PasswordHasher.verifyPassword("other", salt, legacy))
        assertTrue(PasswordHasher.needsRehash(legacy))
    }

    @Test
    fun `garbage in the stored hash is a failed login, not an error`() {
        assertFalse(PasswordHasher.verifyPassword("x", salt, "pbkdf2_sha256\$abc\$zzz"))
        assertFalse(PasswordHasher.verifyPassword("x", salt, "pbkdf2_sha256\$600000"))
    }

    @Test
    fun `five failures lock a username and a success clears it`() {
        val key = "throttle-test-user"
        repeat(4) { LoginThrottle.failed(key) }
        assertFalse(LoginThrottle.isLocked(key))
        LoginThrottle.failed(key)
        assertTrue(LoginThrottle.isLocked(key))
        LoginThrottle.succeeded(key)
        assertEquals(false, LoginThrottle.isLocked(key))
    }
}
