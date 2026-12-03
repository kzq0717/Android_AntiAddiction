package com.tvguardian.antiaddiction.security.pin

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.math.min

data class PinHashRecord(
    val saltBase64: String,
    val derivedHashBase64: String,
    val iterations: Int = 65_536
)

data class SuperModeSession(
    val sessionId: String,
    val activatedAtElapsedMs: Long
)

sealed interface PinVerifyResult {
    data object Success : PinVerifyResult
    data class LockedOut(val remainingLockoutMs: Long) : PinVerifyResult
    data class Failed(val failedAttempts: Int, val nextLockoutMs: Long) : PinVerifyResult
}

/**
 * Stores 6-digit parent PIN as PBKDF2-HMAC-SHA256 + random 16-byte salt (never plaintext).
 * Enforces exponential lockout backoff (1s, 2s, 4s, 8s, 16s, capped at 30s).
 * Super Mode exists strictly in process memory and clears on screen wake, HOME re-entry, or restart.
 */
class PinManager {
    private val secureRandom = SecureRandom()

    @Volatile
    private var activeSuperMode: SuperModeSession? = null

    fun createPinHash(pin: String): PinHashRecord {
        require(pin.length == 6 && pin.all { it.isDigit() }) { "PIN must be exactly 6 digits" }
        val salt = ByteArray(16)
        secureRandom.nextBytes(salt)
        val derived = derive(pin, salt, DEFAULT_ITERATIONS)
        return PinHashRecord(
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            derivedHashBase64 = Base64.getEncoder().encodeToString(derived),
            iterations = DEFAULT_ITERATIONS
        )
    }

    fun verifyPin(
        candidatePin: String,
        stored: PinHashRecord,
        failedAttempts: Int,
        lockoutUntilMs: Long,
        nowMs: Long
    ): PinVerifyResult {
        if (nowMs < lockoutUntilMs) {
            return PinVerifyResult.LockedOut(lockoutUntilMs - nowMs)
        }
        val salt = Base64.getDecoder().decode(stored.saltBase64)
        val expected = Base64.getDecoder().decode(stored.derivedHashBase64)
        val actual = derive(candidatePin, salt, stored.iterations)
        return if (MessageDigest.isEqual(expected, actual)) {
            PinVerifyResult.Success
        } else {
            val nextFailures = failedAttempts + 1
            val backoffMs = computeLockoutMs(nextFailures)
            PinVerifyResult.Failed(nextFailures, backoffMs)
        }
    }

    fun computeLockoutMs(failedAttempts: Int): Long {
        if (failedAttempts <= 0) return 0L
        val shift = min(failedAttempts - 1, 5)
        val seconds = min(30L, 1L shl shift)
        return seconds * 1_000L
    }

    fun activateSuperMode(nowElapsedMs: Long): SuperModeSession {
        val bytes = ByteArray(8)
        secureRandom.nextBytes(bytes)
        val session = SuperModeSession(
            sessionId = Base64.getEncoder().encodeToString(bytes),
            activatedAtElapsedMs = nowElapsedMs
        )
        activeSuperMode = session
        return session
    }

    fun isSuperModeActive(): Boolean = activeSuperMode != null

    fun clearSuperMode() {
        activeSuperMode = null
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    companion object {
        private const val DEFAULT_ITERATIONS = 65_536
    }
}
