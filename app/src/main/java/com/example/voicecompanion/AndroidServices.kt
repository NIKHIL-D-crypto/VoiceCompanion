package com.example.voicecompanion

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.os.Build
import com.example.voicecompanion.engine.AppLaunchResult
import com.example.voicecompanion.engine.AppLauncher
import com.example.voicecompanion.engine.IrController
import com.example.voicecompanion.engine.IrResult
import com.example.voicecompanion.engine.IrSignal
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

/** Transmits IR patterns through Android's device-wide ConsumerIrManager. */
class AndroidIrController(context: Context) : IrController {
    private val manager =
        context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    override val hasEmitter: Boolean
        get() = manager?.hasIrEmitter() == true

    override var defaultBrand: String = "samsung"

    override fun transmit(signal: IrSignal): IrResult {
        val ir = manager ?: return IrResult.NoEmitter
        if (!ir.hasIrEmitter()) return IrResult.NoEmitter
        return runCatching {
            ir.transmit(signal.frequencyHz, signal.pattern)
            IrResult.Sent
        }.getOrElse { error ->
            IrResult.Failed(error.message ?: error.javaClass.simpleName)
        }
    }
}

/**
 * Opens installed launcher apps by display name using Android's standard launcher query.
 * shortcut: substring matching only (no fuzzy/alias map), upgrade when the small LM resolves app names.
 */
class AndroidAppController(private val context: Context) : AppLauncher {
    override fun open(appName: String): AppLaunchResult {
        val query = appName.trim()
        if (query.isEmpty()) return AppLaunchResult.NotFound(appName)
        val pm = context.packageManager
        val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(queryIntent, 0)
        }

        val apps = activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isEmpty()) null else pkg to label
        }.distinctBy { it.first }

        val exact = apps.filter { it.second.equals(query, ignoreCase = true) }
        val matches = exact.ifEmpty { apps.filter { it.second.contains(query, ignoreCase = true) } }

        if (matches.isEmpty()) return AppLaunchResult.NotFound(query)
        if (matches.size > 1) return AppLaunchResult.Ambiguous(matches.map { it.second }.sorted())

        val (pkg, label) = matches.single()
        val launchIntent = pm.getLaunchIntentForPackage(pkg)
            ?: return AppLaunchResult.Failed("app has no launchable screen")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return runCatching {
            context.startActivity(launchIntent)
            AppLaunchResult.Opened(label)
        }.getOrElse { e ->
            AppLaunchResult.Failed(e.javaClass.simpleName)
        }
    }
}
