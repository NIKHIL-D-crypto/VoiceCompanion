package com.example.voicecompanion.engine

/**
 * What happened when the engine handled a request. The app must only describe a task as done
 * when the outcome is [SUCCESS]; every other outcome means nothing was changed (or the engine
 * is waiting for the user).
 */
enum class Outcome {
    /** The request was understood and carried out (or there was nothing to do). */
    SUCCESS,

    /** A detail is missing; the engine asked for it and is waiting for the answer. */
    NEEDS_INFO,

    /** A consequential action is waiting for an explicit yes or no. */
    NEEDS_CONFIRMATION,

    /** The request was understood but could not be completed. Nothing was changed. */
    FAILED,

    /** The request is not something the engine can do. Nothing was changed. */
    UNSUPPORTED,
}

/** [text] is shown in the chat; [spoken] is read aloud (it can be worded for the ear). */
data class EngineReply(
    val outcome: Outcome,
    val text: String,
    val spoken: String = text,
)

data class Note(val id: Long, val text: String, val createdAtMillis: Long)

/** Local note storage. Implementations must report real failures instead of pretending. */
interface NoteStore {
    /** Notes, oldest first. */
    fun all(): List<Note>

    /** Returns the saved note, or null if it could not be saved. */
    fun add(text: String, createdAtMillis: Long): Note?

    /** Returns how many notes were deleted, or null if deleting failed. */
    fun clear(): Int?

    /** Deletes one note. Returns true only if it was really removed. */
    fun remove(id: Long): Boolean

    /** Replaces one note's text. Returns true only if it was really saved. */
    fun update(id: Long, text: String): Boolean
}

/** One countdown timer at a time. All calls happen on the main thread. */
interface TimerService {
    val isRunning: Boolean

    /** Returns false if the timer could not be started (for example one is already running). */
    fun start(seconds: Long, label: String?, onFinished: () -> Unit): Boolean

    /** Returns true if a running timer was cancelled. */
    fun cancel(): Boolean

    /** Whole seconds left, or null when no timer is running. */
    fun remainingSeconds(): Long?

    /** The reminder text of the running timer, or null for a plain timer. */
    fun currentLabel(): String? = null

    /** Something the user should know about how reliable the timer is, or null if there is nothing to say. */
    fun limitation(): String? = null

    /** The screen is going away. A timer that outlives the app keeps running; screen callbacks are dropped. */
    fun detach() {}
}

/** The few preferences the command engine can change. */
interface Settings {
    var voiceReplies: Boolean

    /** Text-to-speech speed multiplier, between [MIN_SPEECH_RATE] and [MAX_SPEECH_RATE]. */
    var speechRate: Float

    companion object {
        const val MIN_SPEECH_RATE = 0.5f
        const val MAX_SPEECH_RATE = 2.0f
        const val DEFAULT_SPEECH_RATE = 1.0f
        const val SPEECH_RATE_STEP = 0.25f
    }
}

/** Result of trying to open another installed app by name. */
sealed class AppLaunchResult {
    data class Opened(val displayName: String) : AppLaunchResult()
    data class NotFound(val query: String) : AppLaunchResult()
    data class Ambiguous(val matches: List<String>) : AppLaunchResult()
    data class Failed(val reason: String) : AppLaunchResult()
}

/** Opens another app on the device. Never claims Opened unless the launch intent actually started. */
interface AppLauncher {
    fun open(appName: String): AppLaunchResult
}

/** One interactive element currently visible on screen (numbered for voice or small-LM selection). */
data class UiElement(
    val id: Int,
    val label: String,
    val editable: Boolean,
    val clickable: Boolean,
)

/** Result of trying to inspect or act on the currently visible app screen. */
sealed class UiActionResult {
    data class Done(val summary: String) : UiActionResult()
    object ServiceDisabled : UiActionResult()
    data class NotFound(val target: String) : UiActionResult()
    data class Failed(val reason: String) : UiActionResult()
}

/** Bridges the engine to Android's AccessibilityService. Never claims Done unless the OS action returned true. */
interface UiController {
    val isEnabled: Boolean
    fun readScreen(): List<UiElement>
    fun clickByLabel(label: String): UiActionResult
    fun clickById(id: Int): UiActionResult
    fun typeInto(target: String?, text: String): UiActionResult
    fun goBack(): UiActionResult
    fun scroll(down: Boolean): UiActionResult
    fun openSettings(): Boolean
}

/**
 * Turns an Android viewIdResourceName (e.g. "com.tv:id/btn_vol_up" or "com.tv:id/icPowerButton")
 * into a clean, speakable label ("Vol up", "Power"), or null if it is a generic layout container ID.
 */
fun humanizeViewId(rawId: String?): String? {
    if (rawId.isNullOrBlank()) return null
    val local = rawId.substringAfter(":id/", rawId).trim()
    if (local.isEmpty()) return null
    val spaced = local
        .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
        .replace('_', ' ')
        .replace('-', ' ')
        .trim()
    val tokens = spaced.split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
    val noiseEdges = setOf("btn", "button", "ic", "icon", "img", "image", "iv", "tv", "fab", "ib", "ll", "rl", "cl")
    while (tokens.size > 1 && tokens.first().lowercase() in noiseEdges) tokens.removeAt(0)
    while (tokens.size > 1 && tokens.last().lowercase() in noiseEdges) tokens.removeAt(tokens.lastIndex)
    val joined = tokens.joinToString(" ").trim()
    if (joined.isEmpty()) return null
    val genericContainers = setOf(
        "content", "root", "container", "layout", "wrapper", "frame",
        "parent", "main", "view", "item", "root layout", "main layout",
    )
    if (joined.lowercase() in genericContainers) return null
    return joined.replaceFirstChar { it.uppercase() }
}

/** One infrared burst: carrier frequency in Hz and alternating on/off durations in microseconds. */
class IrSignal(
    val frequencyHz: Int,
    val pattern: IntArray,
)

/** Result of attempting to transmit an IR signal through the phone's built-in emitter. */
sealed class IrResult {
    object Sent : IrResult()
    object NoEmitter : IrResult()
    data class Failed(val reason: String) : IrResult()
}

/** Bridges the engine to Android's ConsumerIrManager. Never claims Sent unless transmit succeeded. */
interface IrController {
    val hasEmitter: Boolean
    var defaultBrand: String
    fun transmit(signal: IrSignal): IrResult
}
