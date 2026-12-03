package com.tvguardian.antiaddiction.platform.audio

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator

enum class QuizSoundEffect {
    CORRECT,
    WRONG,
    TIMEOUT,
    TICK,
    SETTLE
}

/**
 * Native Android TV audio controller (no WebView / WebAudio).
 * Plays local prompt MP3s via MediaPlayer (from assets without spoiling answers)
 * and short UI feedback tones via ToneGenerator / SoundPool.
 */
class TvAudioPlayer(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null
    private var lastPromptAssetPath: String? = null
    private val toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 65)
    } catch (_: RuntimeException) {
        null
    }

    fun playPromptAsset(relativePath: String) {
        if (relativePath.contains("..") || relativePath.startsWith("/")) return
        lastPromptAssetPath = relativePath
        stopPrompt()
        try {
            val afd = context.assets.openFd(relativePath)
            val player = MediaPlayer()
            player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            player.setOnCompletionListener { it.release() }
            player.prepare()
            player.start()
            mediaPlayer = player
        } catch (_: Exception) {
            // Prototype audio assets may be synthesized separately in full content pack; never crash UI.
        }
    }

    fun replayLastPrompt() {
        val path = lastPromptAssetPath ?: return
        playPromptAsset(path)
    }

    fun playEffect(effect: QuizSoundEffect) {
        val tg = toneGenerator ?: return
        val tone = when (effect) {
            QuizSoundEffect.CORRECT -> ToneGenerator.TONE_PROP_ACK
            QuizSoundEffect.WRONG -> ToneGenerator.TONE_PROP_NACK
            QuizSoundEffect.TIMEOUT -> ToneGenerator.TONE_SUP_ERROR
            QuizSoundEffect.TICK -> ToneGenerator.TONE_PROP_BEEP
            QuizSoundEffect.SETTLE -> ToneGenerator.TONE_PROP_BEEP2
        }
        try {
            tg.startTone(tone, 110)
        } catch (_: RuntimeException) {
            // Ignore audio hardware focus contention
        }
    }

    fun stopPrompt() {
        mediaPlayer?.let {
            try {
                if (it.isPlaying) it.stop()
                it.release()
            } catch (_: Exception) {
                // no-op
            }
        }
        mediaPlayer = null
    }

    fun release() {
        stopPrompt()
        toneGenerator?.release()
    }
}
