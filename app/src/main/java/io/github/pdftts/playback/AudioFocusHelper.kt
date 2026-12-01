package io.github.pdftts.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Audio focus: pause when another app (call, navigation, music) takes over,
 * and resume after a transient interruption ends. Speech is never "ducked"
 * (played quieter) because talking over a navigation prompt is unintelligible.
 */
class AudioFocusHelper(context: Context, private val listener: Listener) {

    interface Listener {
        /** @param transient true if focus is expected to return (phone call, nav prompt). */
        fun onFocusLost(transient: Boolean)
        fun onFocusRegained()
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var hasFocus = false

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    listener.onFocusRegained()
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasFocus = false
                    listener.onFocusLost(transient = false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                -> listener.onFocusLost(transient = true)
            }
        }, Handler(Looper.getMainLooper()))
        .build()

    /** @return true if we may start playing now. */
    fun request(): Boolean {
        if (hasFocus) return true
        hasFocus = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    fun abandon() {
        if (!hasFocus) return
        audioManager.abandonAudioFocusRequest(request)
        hasFocus = false
    }
}
