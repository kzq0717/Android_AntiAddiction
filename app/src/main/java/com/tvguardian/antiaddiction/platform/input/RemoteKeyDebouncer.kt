package com.tvguardian.antiaddiction.platform.input

import com.tvguardian.antiaddiction.domain.policy.AppPolicy

/**
 * Per-KeyCode debouncer tailored for Android TV D-pad remotes:
 * - Confirm/Enter/Menu/Digits use 260ms same-key debounce and reject long-press repeats (repeatCount > 0).
 * - Directional arrows use a shorter window (80ms) and allow controlled repeats for responsive navigation.
 */
class RemoteKeyDebouncer(
    private val confirmDebounceMs: Long = AppPolicy.SAME_CONFIRM_DEBOUNCE_MS,
    private val dpadDebounceMs: Long = AppPolicy.DPAD_DEBOUNCE_MS
) {
    private val lastAcceptedByKey = HashMap<Int, Long>()

    fun shouldAccept(
        keyCode: Int,
        repeatCount: Int,
        isDirectional: Boolean,
        nowElapsedMs: Long
    ): Boolean {
        if (!isDirectional && repeatCount > 0) {
            return false
        }
        val window = if (isDirectional) dpadDebounceMs else confirmDebounceMs
        val prev = lastAcceptedByKey[keyCode]
        if (prev != null && (nowElapsedMs - prev) < window) {
            return false
        }
        lastAcceptedByKey[keyCode] = nowElapsedMs
        return true
    }

    fun reset() {
        lastAcceptedByKey.clear()
    }
}
