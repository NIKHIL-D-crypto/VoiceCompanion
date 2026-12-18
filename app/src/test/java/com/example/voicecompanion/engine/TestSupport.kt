package com.example.voicecompanion.engine

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** A clock the tests can move. 15 December 2026, 15:45 UTC, which is a Tuesday. */
class TestClock(var now: Instant = Instant.parse("2026-12-15T15:45:00Z")) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = now
    fun advanceSeconds(seconds: Long) {
        now = now.plusSeconds(seconds)
    }
}

class FakeNoteStore : NoteStore {
    private val items = mutableListOf<Note>()
    var failAdd = false
    var failClear = false
    var failRemove = false
    var failUpdate = false

    override fun all(): List<Note> = items.toList()

    override fun add(text: String, createdAtMillis: Long): Note? {
        if (failAdd) return null
        val note = Note((items.maxOfOrNull { it.id } ?: 0L) + 1, text, createdAtMillis)
        items += note
        return note
    }

    override fun update(id: Long, text: String): Boolean {
        if (failUpdate) return false
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return false
        items[index] = items[index].copy(text = text)
        return true
    }

    override fun remove(id: Long): Boolean {
        if (failRemove) return false
        return items.removeAll { it.id == id }
    }

    override fun clear(): Int? {
        if (failClear) return null
        val count = items.size
        items.clear()
        return count
    }
}

class FakeTimerService : TimerService {
    var running = false
    var remaining = 0L
    var lastSeconds = 0L
    var lastLabel: String? = null
    var failStart = false
    var note: String? = null
    var detached = false
    private var callback: (() -> Unit)? = null

    override val isRunning: Boolean get() = running

    override fun start(seconds: Long, label: String?, onFinished: () -> Unit): Boolean {
        if (failStart || running) return false
        lastLabel = label
        running = true
        remaining = seconds
        lastSeconds = seconds
        callback = onFinished
        return true
    }

    override fun cancel(): Boolean {
        val was = running
        running = false
        callback = null
        return was
    }

    override fun remainingSeconds(): Long? = if (running) remaining else null

    override fun limitation(): String? = note

    override fun currentLabel(): String? = if (running) lastLabel else null

    override fun detach() {
        detached = true
    }

    /** Pretends the countdown reached zero. */
    fun fire() {
        running = false
        callback?.invoke()
    }
}

class FakeSettings : Settings {
    override var voiceReplies: Boolean = true
    override var speechRate: Float = Settings.DEFAULT_SPEECH_RATE
}

/** Newer Android and JDK versions put a narrow no-break space before AM/PM. */
fun String.plainSpaces(): String = replace('\u202F', ' ').replace('\u00A0', ' ')
