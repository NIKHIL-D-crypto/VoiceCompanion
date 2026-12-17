package com.example.voicecompanion

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.voicecompanion.engine.Note
import com.example.voicecompanion.engine.NoteCodec
import com.example.voicecompanion.engine.NoteStore
import com.example.voicecompanion.engine.Settings
import com.example.voicecompanion.engine.TimerService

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

/**
 * One countdown timer, run with a main-thread [Handler]. It works while the app process is alive.
 * It may ring late if the phone is asleep and it cannot ring if Android closes the app; a timer
 * that survives both needs AlarmManager or a foreground service (a later step).
 */
class HandlerTimerService : TimerService {
    private val handler = Handler(Looper.getMainLooper())
    private var task: Runnable? = null
    private var endsAtElapsedMs = 0L

    override val isRunning: Boolean get() = task != null

    override fun start(seconds: Long, onFinished: () -> Unit): Boolean {
        if (task != null) return false
        val delayMs = seconds * 1000L
        val runnable = Runnable {
            task = null
            onFinished()
        }
        task = runnable
        endsAtElapsedMs = SystemClock.elapsedRealtime() + delayMs
        if (!handler.postDelayed(runnable, delayMs)) {
            task = null
            return false
        }
        return true
    }

    override fun cancel(): Boolean {
        val running = task ?: return false
        handler.removeCallbacks(running)
        task = null
        return true
    }

    override fun remainingSeconds(): Long? {
        if (task == null) return null
        val leftMs = endsAtElapsedMs - SystemClock.elapsedRealtime()
        return if (leftMs <= 0) 0L else (leftMs + 999) / 1000
    }
}
