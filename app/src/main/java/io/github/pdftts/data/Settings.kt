package io.github.pdftts.data

import android.content.Context
import androidx.core.content.edit
import io.github.pdftts.tts.VoiceRef

/**
 * Small persisted preferences: chosen voice, speed, last document and the
 * reading position of each document (so reopening a PDF resumes where you
 * stopped). SharedPreferences is plenty for this amount of data.
 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var voice: VoiceRef?
        get() = VoiceRef.decode(prefs.getString(KEY_VOICE, null))
        set(value) = prefs.edit { putString(KEY_VOICE, value?.encode()) }

    var speed: Float
        get() = prefs.getFloat(KEY_SPEED, 1.0f)
        set(value) = prefs.edit { putFloat(KEY_SPEED, value) }

    /** Last opened document, used for "Continue reading". */
    var lastDocument: Pair<String, String>?
        get() {
            val uri = prefs.getString(KEY_LAST_URI, null) ?: return null
            return uri to (prefs.getString(KEY_LAST_TITLE, null) ?: "Document")
        }
        set(value) = prefs.edit {
            putString(KEY_LAST_URI, value?.first)
            putString(KEY_LAST_TITLE, value?.second)
        }

    fun position(documentKey: String): Int = prefs.getInt(positionKey(documentKey), 0)

    fun savePosition(documentKey: String, segmentIndex: Int) =
        prefs.edit { putInt(positionKey(documentKey), segmentIndex) }

    private fun positionKey(documentKey: String) = "pos_" + documentKey.hashCode().toUInt().toString(16)

    private companion object {
        const val KEY_VOICE = "voice"
        const val KEY_SPEED = "speed"
        const val KEY_LAST_URI = "last_uri"
        const val KEY_LAST_TITLE = "last_title"
    }
}
