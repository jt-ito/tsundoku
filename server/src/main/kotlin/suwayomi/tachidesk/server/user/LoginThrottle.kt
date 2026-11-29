package suwayomi.tachidesk.server.user

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Slows down password guessing: after [FREE_ATTEMPTS] failed logins a username is locked for a time that doubles with
 * every further failure (up to [MAX_LOCK_MS]); a correct login clears it. It also keeps hold of recent successful
 * checks, so a client that sends its password with every request (HTTP basic auth) does not pay for the slow hash each
 * time.
 */
object LoginThrottle {
    private const val FREE_ATTEMPTS = 5
    private const val BASE_LOCK_MS = 15_000L
    private const val MAX_LOCK_MS = 15 * 60_000L
    private const val CACHE_MS = 5 * 60_000L
    private const val MAX_ENTRIES = 5_000

    private class Failures(
        var count: Int,
        var lockedUntil: Long,
    )

    private val failures = ConcurrentHashMap<String, Failures>()
    private val verified = ConcurrentHashMap<String, Long>()

    fun isLocked(key: String): Boolean = (failures[key]?.lockedUntil ?: 0L) > System.currentTimeMillis()

    fun failed(key: String) {
        val now = System.currentTimeMillis()
        prune(now)
        val entry = failures.computeIfAbsent(key) { Failures(0, 0) }
        synchronized(entry) {
            entry.count++
            if (entry.count >= FREE_ATTEMPTS) {
                val shift = (entry.count - FREE_ATTEMPTS).coerceAtMost(10)
                entry.lockedUntil = now + (BASE_LOCK_MS shl shift).coerceAtMost(MAX_LOCK_MS)
            }
        }
    }

    fun succeeded(key: String) {
        failures.remove(key)
    }

    /** [verify] unless this exact username, password and stored hash was accepted a moment ago. */
    fun verifyCached(
        username: String,
        password: String,
        storedHash: String,
        verify: () -> Boolean,
    ): Boolean {
        val now = System.currentTimeMillis()
        val key =
            MessageDigest
                .getInstance("SHA-256")
                .digest("$username\u0000$password\u0000$storedHash".toByteArray())
                .joinToString("") { "%02x".format(it) }
        if ((verified[key] ?: 0L) > now) {
            return true
        }
        val ok = verify()
        if (ok) {
            prune(now)
            verified[key] = now + CACHE_MS
        }
        return ok
    }

    private fun prune(now: Long) {
        if (verified.size > MAX_ENTRIES) verified.entries.removeIf { it.value <= now }
        if (failures.size > MAX_ENTRIES) failures.entries.removeIf { it.value.lockedUntil <= now }
    }
}
