package com.tvguardian.antiaddiction.security.license

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.tvguardian.antiaddiction.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LicenseStatus {
    UNREGISTERED,
    PENDING,
    ACTIVE,
    EXPIRED,
    REVOKED,
    OFFLINE_REQUIRED
}

data class LicenseCheckOutcome(
    val deviceCode: String,
    val authorized: Boolean,
    val status: LicenseStatus,
    val planType: String? = null,
    val expiresAtEpochMs: Long? = null,
    val approvedAtEpochMs: Long? = null,
    val fromOfflineCache: Boolean = false,
    val message: String = ""
)

data class CachedLicenseEval(
    val authorized: Boolean,
    val status: LicenseStatus,
    val reason: String
)

/**
 * Pure unit-testable offline license validity evaluator with anti-clock-rollback checks.
 */
object LicenseValidityEvaluator {
    const val DEFAULT_OFFLINE_GRACE_MS: Long = 7L * 24L * 60L * 60L * 1000L
    const val CLOCK_ROLLBACK_TOLERANCE_MS: Long = 10L * 60L * 1000L

    fun evaluateCached(
        status: String?,
        expiresAtEpochMs: Long?,
        serverTimeAtCheckMs: Long,
        lastCheckedElapsedMs: Long,
        nowEpochMs: Long,
        nowElapsedMs: Long,
        offlineGraceMs: Long = DEFAULT_OFFLINE_GRACE_MS
    ): CachedLicenseEval {
        if (status != LicenseStatus.ACTIVE.name) {
            return CachedLicenseEval(
                authorized = false,
                status = parseStatus(status),
                reason = "当前设备尚未获得有效授权，请联网后点击「申请授权使用」。"
            )
        }
        if (serverTimeAtCheckMs <= 0L || lastCheckedElapsedMs < 0L) {
            return CachedLicenseEval(
                authorized = false,
                status = LicenseStatus.OFFLINE_REQUIRED,
                reason = "缺少历史在线核验记录，请连接网络重新核验授权。"
            )
        }
        // Device rebooted (elapsedRealtime reset) or clock moved backwards significantly.
        if (nowElapsedMs < lastCheckedElapsedMs) {
            return CachedLicenseEval(
                authorized = false,
                status = LicenseStatus.OFFLINE_REQUIRED,
                reason = "设备已重启，请保持联网完成本次开机授权到期核验。"
            )
        }
        if (nowEpochMs + CLOCK_ROLLBACK_TOLERANCE_MS < serverTimeAtCheckMs) {
            return CachedLicenseEval(
                authorized = false,
                status = LicenseStatus.OFFLINE_REQUIRED,
                reason = "检测到电视系统时间回拨，请联网校准时间后重新核验授权。"
            )
        }
        val elapsedSinceCheck = nowElapsedMs - lastCheckedElapsedMs
        if (elapsedSinceCheck > offlineGraceMs) {
            return CachedLicenseEval(
                authorized = false,
                status = LicenseStatus.OFFLINE_REQUIRED,
                reason = "离线缓存已超过 7 天宽限期，请连接网络重新核验授权有效期。"
            )
        }
        val estimatedServerNow = serverTimeAtCheckMs + elapsedSinceCheck
        val effectiveNow = maxOf(nowEpochMs, estimatedServerNow)
        if (expiresAtEpochMs != null && effectiveNow >= expiresAtEpochMs) {
            return CachedLicenseEval(
                authorized = false,
                status = LicenseStatus.EXPIRED,
                reason = "当前设备授权已到期，请续期后点击「刷新授权状态」。"
            )
        }
        return CachedLicenseEval(
            authorized = true,
            status = LicenseStatus.ACTIVE,
            reason = "离线宽限期内授权有效（下次联网将自动同步最新到期时间）。"
        )
    }

    fun parseStatus(raw: String?): LicenseStatus {
        return when (raw?.uppercase(Locale.US)) {
            "ACTIVE" -> LicenseStatus.ACTIVE
            "PENDING" -> LicenseStatus.PENDING
            "EXPIRED" -> LicenseStatus.EXPIRED
            "REVOKED" -> LicenseStatus.REVOKED
            else -> LicenseStatus.UNREGISTERED
        }
    }
}

/**
 * Handles V1.3 hardware-code authorization request and startup expiry verification
 * against the self-hosted TV Guardian license server using standard HttpURLConnection (API 21+).
 */
class LicenseManager(
    private val context: Context,
    private val baseUrl: String = BuildConfig.LICENSE_SERVER_BASE_URL
) {

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    val deviceCode: String by lazy {
        HardwareDeviceIdProvider.resolveDeviceCode(context)
    }

    fun checkAuthorizationOnStartup(): LicenseCheckOutcome {
        val cleanBase = baseUrl.trimEnd('/')
        val encodedCode = URLEncoder.encode(deviceCode, "UTF-8")
        val endpoint = "$cleanBase/api/license/status?deviceCode=$encodedCode"

        return try {
            val responseJson = executeRequest(method = "GET", urlString = endpoint, jsonBody = null)
            parseAndCacheResponse(responseJson)
        } catch (_: Throwable) {
            evaluateOfflineFallback()
        }
    }

    fun requestAuthorization(): LicenseCheckOutcome {
        val cleanBase = baseUrl.trimEnd('/')
        val endpoint = "$cleanBase/api/license/request"
        val body = JSONObject().apply {
            put("deviceCode", deviceCode)
            put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("androidApi", Build.VERSION.SDK_INT)
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()

        return try {
            val responseJson = executeRequest(method = "POST", urlString = endpoint, jsonBody = body)
            parseAndCacheResponse(responseJson)
        } catch (err: Throwable) {
            LicenseCheckOutcome(
                deviceCode = deviceCode,
                authorized = false,
                status = LicenseStatus.OFFLINE_REQUIRED,
                message = "连接授权服务器失败，请检查电视网络或确认服务端地址配置（${err.javaClass.simpleName}）。"
            )
        }
    }

    fun formatExpiry(expiresAtEpochMs: Long?): String {
        if (expiresAtEpochMs == null) return "永久有效"
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return formatter.format(Date(expiresAtEpochMs))
    }

    private fun parseAndCacheResponse(json: JSONObject): LicenseCheckOutcome {
        val status = LicenseValidityEvaluator.parseStatus(json.optString("status", "UNREGISTERED"))
        val authorized = json.optBoolean("authorized", false) && status == LicenseStatus.ACTIVE
        val planType = if (json.isNull("planType")) null else json.optString("planType", "").ifBlank { null }
        val expiresAt = if (json.isNull("expiresAt") || !json.has("expiresAt")) null else json.optLong("expiresAt")
        val approvedAt = if (json.isNull("approvedAt") || !json.has("approvedAt")) null else json.optLong("approvedAt")
        val serverTimeMs = json.optLong("serverTimeMs", System.currentTimeMillis())

        prefs.edit()
            .putString(KEY_STATUS, status.name)
            .putString(KEY_PLAN_TYPE, planType.orEmpty())
            .putLong(KEY_EXPIRES_AT, expiresAt ?: -1L)
            .putLong(KEY_APPROVED_AT, approvedAt ?: -1L)
            .putLong(KEY_SERVER_TIME_MS, serverTimeMs)
            .putLong(KEY_LAST_ELAPSED_MS, SystemClock.elapsedRealtime())
            .apply()

        val message = when {
            authorized -> "授权有效 · 有效期至：${formatExpiry(expiresAt)}"
            status == LicenseStatus.PENDING -> "已向授权端提交唯一码，请等待管理员审批后点击「刷新授权状态」。"
            status == LicenseStatus.EXPIRED -> "设备授权已于 ${formatExpiry(expiresAt)} 到期，请联系管理员续期或重新申请。"
            status == LicenseStatus.REVOKED -> "设备授权已被吊销，请联系管理员处理。"
            else -> "当前设备尚未授权，请按遥控器确认键点击「申请授权使用」。"
        }

        return LicenseCheckOutcome(
            deviceCode = deviceCode,
            authorized = authorized,
            status = status,
            planType = planType,
            expiresAtEpochMs = expiresAt,
            approvedAtEpochMs = approvedAt,
            fromOfflineCache = false,
            message = message
        )
    }

    private fun evaluateOfflineFallback(): LicenseCheckOutcome {
        val cachedStatus = prefs.getString(KEY_STATUS, null)
        val rawExp = prefs.getLong(KEY_EXPIRES_AT, -1L)
        val expiresAt = if (rawExp > 0L) rawExp else null
        val rawApproved = prefs.getLong(KEY_APPROVED_AT, -1L)
        val approvedAt = if (rawApproved > 0L) rawApproved else null
        val planType = prefs.getString(KEY_PLAN_TYPE, "").orEmpty().ifBlank { null }
        val serverTimeMs = prefs.getLong(KEY_SERVER_TIME_MS, 0L)
        val lastElapsedMs = prefs.getLong(KEY_LAST_ELAPSED_MS, -1L)

        val eval = LicenseValidityEvaluator.evaluateCached(
            status = cachedStatus,
            expiresAtEpochMs = expiresAt,
            serverTimeAtCheckMs = serverTimeMs,
            lastCheckedElapsedMs = lastElapsedMs,
            nowEpochMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime()
        )
        return LicenseCheckOutcome(
            deviceCode = deviceCode,
            authorized = eval.authorized,
            status = eval.status,
            planType = planType,
            expiresAtEpochMs = expiresAt,
            approvedAtEpochMs = approvedAt,
            fromOfflineCache = true,
            message = eval.reason
        )
    }

    private fun executeRequest(method: String, urlString: String, jsonBody: String?): JSONObject {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        try {
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                "{}"
            }
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: $text")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val PREFS_NAME = "tvguardian_license_v13"
        private const val KEY_STATUS = "status"
        private const val KEY_PLAN_TYPE = "plan_type"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_APPROVED_AT = "approved_at"
        private const val KEY_SERVER_TIME_MS = "server_time_ms"
        private const val KEY_LAST_ELAPSED_MS = "last_elapsed_ms"
        private const val TIMEOUT_MS = 6_000
    }
}
