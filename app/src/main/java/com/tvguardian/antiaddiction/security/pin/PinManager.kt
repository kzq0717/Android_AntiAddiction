package com.tvguardian.antiaddiction.security.pin

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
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
 * Uses HmacSHA256 directly so it works identically on Android 5.0 (API 21) through Android 15 (API 35).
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
            saltBase64 = encodeBase64(salt),
            derivedHashBase64 = encodeBase64(derived),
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
        val salt = decodeBase64(stored.saltBase64)
        val expected = decodeBase64(stored.derivedHashBase64)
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
            sessionId = encodeBase64(bytes),
            activatedAtElapsedMs = nowElapsedMs
        )
        activeSuperMode = session
        return session
    }

    fun isSuperModeActive(): Boolean = activeSuperMode != null

    fun clearSuperMode() {
        activeSuperMode = null
    }

    /** RFC-2898 PBKDF2-HMAC-SHA256 producing a 32-byte (256-bit) derived key on API 21+. */
    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(pin.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val saltWithBlock = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, saltWithBlock, 0, salt.size)
        saltWithBlock[salt.size] = 0
        saltWithBlock[salt.size + 1] = 0
        saltWithBlock[salt.size + 2] = 0
        saltWithBlock[salt.size + 3] = 1

        var u = mac.doFinal(saltWithBlock)
        val result = u.copyOf()
        for (i in 2..iterations) {
            u = mac.doFinal(u)
            for (j in result.indices) {
                result[j] = (result[j].toInt() xor u[j].toInt()).toByte()
            }
        }
        return result
    }

    private fun encodeBase64(input: ByteArray): String {
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val hasB1 = i + 1 < input.size
            val hasB2 = i + 2 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64_CHARS[(triple ushr 18) and 0x3F])
            out.append(B64_CHARS[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) B64_CHARS[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) B64_CHARS[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    private fun decodeBase64(encoded: String): ByteArray {
        val clean = encoded.trim()
        if (clean.isEmpty()) return ByteArray(0)
        val out = ArrayList<Byte>((clean.length * 3) / 4)
        var i = 0
        while (i + 3 < clean.length) {
            val c0 = decodeChar(clean[i])
            val c1 = decodeChar(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') -1 else decodeChar(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') -1 else decodeChar(clean[i + 3])
            val triple = (c0 shl 18) or (c1 shl 12) or ((if (c2 >= 0) c2 else 0) shl 6) or (if (c3 >= 0) c3 else 0)
            out.add(((triple ushr 16) and 0xFF).toByte())
            if (c2 >= 0) out.add(((triple ushr 8) and 0xFF).toByte())
            if (c3 >= 0) out.add((triple and 0xFF).toByte())
            i += 4
        }
        return out.toByteArray()
    }

    private fun decodeChar(c: Char): Int = when (c) {
        in 'A'..'Z' -> c.code - 'A'.code
        in 'a'..'z' -> c.code - 'a'.code + 26
        in '0'..'9' -> c.code - '0'.code + 52
        '+' -> 62
        '/' -> 63
        else -> 0
    }

    companion object {
        private const val DEFAULT_ITERATIONS = 65_536
        private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    }
}
