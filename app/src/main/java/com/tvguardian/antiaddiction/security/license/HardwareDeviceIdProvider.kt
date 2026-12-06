package com.tvguardian.antiaddiction.security.license

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import java.util.UUID

/**
 * Generates a deterministic, non-editable device hardware unique code in the format:
 *   TVG-XXXX-XXXX-XXXX
 *
 * Compatible with Android 5.0+ (API 21) domestic smart TVs (Haier/Xiaomi/Hisense/TCL)
 * as well as Android TV / Google TV (API 34/35).
 */
object HardwareDeviceIdProvider {

    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    fun resolveDeviceCode(context: Context): String {
        val widevineHex = readWidevineIdHex()
        val androidId = readAndroidId(context)
        val fingerprint = listOf(
            widevineHex,
            androidId,
            Build.BRAND.orEmpty(),
            Build.MANUFACTURER.orEmpty(),
            Build.BOARD.orEmpty(),
            Build.HARDWARE.orEmpty(),
            Build.DEVICE.orEmpty(),
            Build.MODEL.orEmpty()
        ).joinToString("|")

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(fingerprint.toByteArray(Charsets.UTF_8))
        return formatFromDigest(digest)
    }

    /**
     * Pure deterministic formatter from a SHA-256 digest (unit-tested on JVM).
     */
    fun formatFromDigest(digest: ByteArray): String {
        require(digest.size >= 12) { "SHA-256 digest must contain at least 12 bytes" }
        val chars = CharArray(12) { idx ->
            val unsigned = digest[idx].toInt() and 0xFF
            ALPHABET[unsigned and 0x1F]
        }
        val raw = String(chars)
        return "TVG-${raw.substring(0, 4)}-${raw.substring(4, 8)}-${raw.substring(8, 12)}"
    }

    private fun readWidevineIdHex(): String {
        var drm: MediaDrm? = null
        return try {
            drm = MediaDrm(WIDEVINE_UUID)
            val bytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        } catch (_: Throwable) {
            // Some low-end or AOSP boxes lack Widevine provisioning; fall back to ANDROID_ID + hardware props.
            ""
        } finally {
            if (drm != null) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        drm.close()
                    } else {
                        @Suppress("DEPRECATION")
                        drm.release()
                    }
                } catch (_: Throwable) {
                    // Ignore cleanup errors on vendor DRM HALs.
                }
            }
        }
    }

    private fun readAndroidId(context: Context): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }
}
