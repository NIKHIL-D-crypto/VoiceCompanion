package com.example.voicecompanion.engine

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The offline command engine. It understands a fixed set of commands (time, date, simple maths,
 * notes, one timer, voice settings), asks for details that are missing instead of guessing, asks
 * for confirmation before deleting, and reports what actually happened: a reply only says a task
 * is done when the underlying store, timer or setting confirmed it.
 *
 * Everything here runs on the main thread and has no Android dependencies, so it can be tested
 * on a plain JVM.
 */
class CommandEngine(
    private val clock: Clock,
    private val notes: NoteStore,
    private val timers: TimerService,
    private val settings: Settings,
    private val locale: Locale = Locale.getDefault(),
) {
    /** Called for things that happen later, such as a timer finishing. */
    var asyncListener: ((EngineReply) -> Unit)? = null

    private sealed class Pending(val createdAt: Instant) {
        class TimerDuration(at: Instant) : Pending(at)
        class NoteText(at: Instant) : Pending(at)
        class ConfirmClearNotes(at: Instant) : Pending(at)
    }

    private var pending: Pending? = null

    fun handle(input: String): EngineReply {
        val text = input.trim()
        if (text.isEmpty()) return failed("I didn't get anything to work with.")
        if (text.length > MAX_INPUT_LENGTH) {
            return failed("That message is too long for me. Please keep it under $MAX_INPUT_LENGTH characters.")
        }
        val waiting = pending
        if (waiting != null) {
            if (Duration.between(waiting.createdAt, clock.instant()) > PENDING_TTL) {
                pending = null // the question is stale; treat this as a fresh request
            } else {
                handlePending(waiting, text)?.let { return it }
            }
        }
        return execute(CommandParser.parse(text))
    }

    /** Stops the timer and forgets any open question. Call when the app is closing. */
    fun shutdown() {
        timers.cancel()
        pending = null
        asyncListener = null
    }

    // ---------------------------------------------------------------- follow-up answers

    /** Returns a reply, or null to let the text be handled as a brand-new request. */
    private fun handlePending(waiting: Pending, text: String): EngineReply? {
        val norm = CommandParser.cleanAndNormalize(text)
        return when (waiting) {
            is Pending.NoteText -> {
                pending = null
                if (CANCEL.matches(norm)) ok("Okay, I didn't save a note.") else saveNote(text)
            }
            is Pending.TimerDuration -> {
                if (CANCEL.matches(norm)) {
                    pending = null
                    return ok("Okay, no timer.")
                }
                val seconds = DurationParser.parse(norm)
                if (seconds != null) {
                    pending = null
                    return startTimer(seconds)
                }
                if (BARE_NUMBER.matches(NumberWords.replaceWords(norm))) {
                    return EngineReply(Outcome.NEEDS_INFO, "$norm what? Say, for example, 5 minutes or 30 seconds.")
                }
                if (CommandParser.parse(text) != Parsed.Unsupported) {
                    pending = null
                    return null
                }
                EngineReply(Outcome.NEEDS_INFO, "I need a length of time, like 5 minutes or 30 seconds. Or say cancel.")
            }
            is Pending.ConfirmClearNotes -> {
                if (YES.matches(norm)) {
                    pending = null
                    return clearNotes()
                }
                if (NO.matches(norm) || CANCEL.matches(norm)) {
                    pending = null
                    return ok("Okay, I kept your notes.")
                }
                val count = notes.all().size
                EngineReply(
                    Outcome.NEEDS_CONFIRMATION,
                    "Please say yes to delete your ${plural(count, "note")}, or no to keep them.",
                )
            }
        }
    }

    // ---------------------------------------------------------------- running commands

    private fun execute(parsed: Parsed): EngineReply = when (parsed) {
        is Parsed.Ok -> run(parsed.command)
        is Parsed.NeedsInfo -> askFor(parsed.missing)
        is Parsed.Invalid -> failed(parsed.message)
        Parsed.Unsupported -> EngineReply(Outcome.UNSUPPORTED, UNSUPPORTED_TEXT)
    }

    private fun askFor(missing: Missing): EngineReply {
        val now = clock.instant()
        return when (missing) {
            Missing.NOTE_TEXT -> {
                pending = Pending.NoteText(now)
                EngineReply(Outcome.NEEDS_INFO, "What should I write in the note?")
            }
            Missing.TIMER_DURATION -> {
                pending = Pending.TimerDuration(now)
                EngineReply(Outcome.NEEDS_INFO, "How long should the timer run?")
            }
        }
    }

    private fun run(command: Command): EngineReply = when (command) {
        Command.Help -> ok(HELP_TEXT, HELP_SPOKEN)
        Command.GetTime -> currentTime()
        Command.GetDate -> currentDate()
        is Command.Calculate -> calculate(command.tokens)
        is Command.CreateNote -> saveNote(command.text)
        is Command.ReadNotes -> readNotes(command.lastOnly)
        Command.ClearNotes -> askToClearNotes()
        is Command.StartTimer -> startTimer(command.seconds)
        Command.CancelTimer -> cancelTimer()
        Command.TimerStatus -> timerStatus()
        is Command.SetVoiceReplies -> setVoiceReplies(command.on)
        is Command.ChangeSpeed -> changeSpeed(command.change)
    }

    private fun currentTime(): EngineReply {
        val formatted = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(locale).format(ZonedDateTime.now(clock))
        return ok("It's $formatted.")
    }

    private fun currentDate(): EngineReply {
        val formatted = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
            .withLocale(locale).format(ZonedDateTime.now(clock))
        return ok("Today is $formatted.")
    }

    private fun calculate(tokens: List<MathToken>): EngineReply = try {
        val answer = Calculator.format(Calculator.evaluate(tokens))
        val sum = Calculator.render(tokens)
        ok("${sum.display} = $answer", "${sum.spoken} is $answer")
    } catch (e: CalcException) {
        failed(e.message ?: "I couldn't work that out.")
    }

    // ---------------------------------------------------------------- notes

    private fun saveNote(rawText: String): EngineReply {
        val body = rawText.trim()
        if (body.isEmpty()) return askFor(Missing.NOTE_TEXT)
        if (body.length > MAX_NOTE_LENGTH) {
            return failed("That note is too long. Notes can be up to $MAX_NOTE_LENGTH characters.")
        }
        val saved = notes.add(body, clock.millis())
        val stored = saved != null && notes.all().any { it.id == saved.id }
        if (!stored) return failed("I couldn't save that note, so nothing was stored.")
        val count = notes.all().size
        return ok(
            "Saved: \"$body\" (you now have ${plural(count, "note")}).",
            "Okay, I saved your note: $body.",
        )
    }

    private fun readNotes(lastOnly: Boolean): EngineReply {
        val all = notes.all()
        if (all.isEmpty()) return ok("You have no notes.")
        if (lastOnly) {
            val last = all.last()
            return ok("Your last note: \"${last.text}\"", "Your last note says: ${last.text}")
        }
        val skipped = maxOf(0, all.size - MAX_NOTES_READ)
        val shown = all.drop(skipped)
        val header = if (skipped == 0) {
            "You have ${plural(all.size, "note")}"
        } else {
            "You have ${all.size} notes. Here are the latest ${shown.size}"
        }
        val lines = shown.mapIndexed { i, n -> "${skipped + i + 1}. ${n.text}" }
        val spoken = shown.mapIndexed { i, n -> "Note ${skipped + i + 1}: ${n.text}." }
        return ok("$header:\n" + lines.joinToString("\n"), "$header. " + spoken.joinToString(" "))
    }

    private fun askToClearNotes(): EngineReply {
        val count = notes.all().size
        if (count == 0) return ok("You have no notes to delete.")
        pending = Pending.ConfirmClearNotes(clock.instant())
        return EngineReply(
            Outcome.NEEDS_CONFIRMATION,
            "Delete all ${plural(count, "note")}? Say yes to confirm or no to keep them.",
        )
    }

    private fun clearNotes(): EngineReply {
        val deleted = notes.clear() ?: return failed("I couldn't delete your notes.")
        if (notes.all().isNotEmpty()) return failed("I couldn't delete all of your notes.")
        return ok("Deleted ${plural(deleted, "note")}.")
    }

    // ---------------------------------------------------------------- timer

    private fun startTimer(seconds: Long): EngineReply {
        if (seconds < DurationParser.MIN_SECONDS || seconds > DurationParser.MAX_SECONDS) {
            return failed("Timers can run from 1 second to 24 hours.")
        }
        if (timers.isRunning) {
            val left = timers.remainingSeconds()?.let { " (${DurationParser.humanize(it)} left)" }.orEmpty()
            return failed("A timer is already running$left. Say \"cancel timer\" first.")
        }
        val label = DurationParser.humanize(seconds)
        val started = timers.start(seconds) {
            asyncListener?.invoke(EngineReply(Outcome.SUCCESS, "Time's up! Your timer for $label is done."))
        }
        if (!started) return failed("I couldn't start the timer, so none is running.")
        return ok("Timer set for $label. $TIMER_CAVEAT", "Timer set for $label.")
    }

    private fun cancelTimer(): EngineReply =
        if (timers.cancel()) ok("Timer cancelled.") else ok("There's no timer running.")

    private fun timerStatus(): EngineReply {
        val left = timers.remainingSeconds() ?: return ok("There's no timer running.")
        return if (left <= 0) {
            ok("The timer is about to go off.")
        } else {
            ok("About ${DurationParser.humanize(left)} left on the timer.")
        }
    }

    // ---------------------------------------------------------------- preferences

    private fun setVoiceReplies(on: Boolean): EngineReply {
        settings.voiceReplies = on
        if (settings.voiceReplies != on) return failed("I couldn't change that setting.")
        return if (on) ok("Voice replies are on.") else ok("Voice replies are off. I'll answer in text only.")
    }

    private fun changeSpeed(change: SpeedChange): EngineReply {
        val current = settings.speechRate
        val target = when (change) {
            SpeedChange.FASTER -> minOf(Settings.MAX_SPEECH_RATE, current + Settings.SPEECH_RATE_STEP)
            SpeedChange.SLOWER -> maxOf(Settings.MIN_SPEECH_RATE, current - Settings.SPEECH_RATE_STEP)
            SpeedChange.NORMAL -> Settings.DEFAULT_SPEECH_RATE
        }
        if (target == current) {
            return ok(
                when (change) {
                    SpeedChange.FASTER -> "I'm already speaking as fast as I can (${formatRate(current)}\u00D7)."
                    SpeedChange.SLOWER -> "I'm already speaking as slowly as I can (${formatRate(current)}\u00D7)."
                    SpeedChange.NORMAL -> "I'm already speaking at normal speed."
                },
            )
        }
        settings.speechRate = target
        if (settings.speechRate != target) return failed("I couldn't change my speaking speed.")
        val shown = formatRate(target)
        return when (change) {
            SpeedChange.FASTER -> ok("Okay, I'll speak faster ($shown\u00D7).", "Okay, I'll speak faster.")
            SpeedChange.SLOWER -> ok("Okay, I'll speak slower ($shown\u00D7).", "Okay, I'll speak slower.")
            SpeedChange.NORMAL -> ok("Okay, back to normal speed.")
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun ok(text: String, spoken: String = text) = EngineReply(Outcome.SUCCESS, text, spoken)

    private fun failed(text: String) = EngineReply(Outcome.FAILED, text)

    private fun plural(count: Int, word: String) = if (count == 1) "1 $word" else "$count ${word}s"

    private fun formatRate(rate: Float): String =
        String.format(Locale.US, "%.2f", rate).trimEnd('0').trimEnd('.')

    companion object {
        const val MAX_INPUT_LENGTH = 1000
        const val MAX_NOTE_LENGTH = 1000
        private const val MAX_NOTES_READ = 5
        private val PENDING_TTL: Duration = Duration.ofSeconds(60)

        private val CANCEL = Regex(
            "^(?:cancel|never ?mind|forget it|stop|no|nope|no thanks|dont|do not|skip|abort|leave it)(?: it| that)?$",
        )
        private val YES = Regex(
            "^(?:yes|yeah|yep|yup|sure|ok|okay|confirm|do it|go ahead|yes please|yes delete(?: them| all| it)?|delete them|delete (?:them )?all)$",
        )
        private val NO = Regex("^(?:no|nope|no thanks|dont|do not|keep them|keep it)$")
        private val BARE_NUMBER = Regex("^\\d+(?:\\.\\d+)?$")

        const val UNSUPPORTED_TEXT =
            "Sorry, I can't do that yet. I can tell the time and date, do simple maths, keep notes, " +
                "run a timer and change my voice settings. Say \"help\" for examples."

        const val HELP_TEXT = "Here is what I can do, with no internet needed:\n" +
            "\u2022 Time and date: \"what time is it\", \"what's the date\"\n" +
            "\u2022 Maths: \"what is 12 times 5\", \"20 percent of 150\"\n" +
            "\u2022 Notes: \"take a note buy milk\", \"read my notes\", \"delete my notes\"\n" +
            "\u2022 Timer: \"set a timer for 5 minutes\", \"how much time is left\", \"cancel the timer\"\n" +
            "\u2022 Voice: \"mute\", \"unmute\", \"speak faster\", \"speak slower\""

        const val TIMER_CAVEAT =
            "(Keep the app open: it may ring late if the phone is asleep, and won't ring if Android closes the app.)"

        const val HELP_SPOKEN =
            "I can tell you the time and date, do simple maths, keep notes, run a timer, " +
                "and change how I speak. The examples are on the screen."
    }
}
