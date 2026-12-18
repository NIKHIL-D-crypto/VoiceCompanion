package com.example.voicecompanion

import android.content.Context
import com.example.voicecompanion.engine.Note
import com.example.voicecompanion.engine.NoteCodec
import com.example.voicecompanion.engine.NoteStore
import com.example.voicecompanion.engine.Settings

/**
 * Notes kept in the app's private storage (never backed up, never sent anywhere). Every write is
 * committed immediately, so a failed write is reported to the engine instead of being assumed.
 */
class PrefsNoteStore(context: Context) : NoteStore {
    private val prefs = context.getSharedPreferences("voice_companion_notes", Context.MODE_PRIVATE)
    private var cache: List<Note> = NoteCodec.decode(prefs.getString(KEY, "").orEmpty())

    override fun all(): List<Note> = cache

    override fun add(text: String, createdAtMillis: Long): Note? {
        val note = Note((cache.maxOfOrNull { it.id } ?: 0L) + 1, text, createdAtMillis)
        val updated = cache + note
        if (!prefs.edit().putString(KEY, NoteCodec.encode(updated)).commit()) return null
        cache = updated
        return note
    }

    override fun clear(): Int? {
        val count = cache.size
        if (!prefs.edit().remove(KEY).commit()) return null
        cache = emptyList()
        return count
    }

    override fun remove(id: Long): Boolean {
        if (cache.none { it.id == id }) return false
        val updated = cache.filterNot { it.id == id }
        if (!prefs.edit().putString(KEY, NoteCodec.encode(updated)).commit()) return false
        cache = updated
        return true
    }

    override fun update(id: Long, text: String): Boolean {
        if (cache.none { it.id == id }) return false
        val updated = cache.map { if (it.id == id) it.copy(text = text) else it }
        if (!prefs.edit().putString(KEY, NoteCodec.encode(updated)).commit()) return false
        cache = updated
        return true
    }

    private companion object {
        const val KEY = "notes"
    }
}

/** The two voice preferences. The new value takes effect at once and is saved in the background. */
class PrefsSettings(context: Context) : Settings {
    private val prefs = context.getSharedPreferences("voice_companion_settings", Context.MODE_PRIVATE)

    override var voiceReplies: Boolean = prefs.getBoolean("voice_replies", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("voice_replies", value).apply()
        }

    override var speechRate: Float = prefs.getFloat("speech_rate", Settings.DEFAULT_SPEECH_RATE)
        .coerceIn(Settings.MIN_SPEECH_RATE, Settings.MAX_SPEECH_RATE)
        set(value) {
            field = value.coerceIn(Settings.MIN_SPEECH_RATE, Settings.MAX_SPEECH_RATE)
            prefs.edit().putFloat("speech_rate", field).apply()
        }
}
