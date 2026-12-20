package com.example.voicecompanion.engine

import java.time.Clock
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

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
    private val random: Random = Random.Default,
    private val apps: AppLauncher? = null,
    private val ui: UiController? = null,
    private val lm: SmallLmResolver? = null,
    private val ir: IrController? = null,
) {
    /** Called for things that happen later, such as a timer finishing. */
    var asyncListener: ((EngineReply) -> Unit)? = null

    private sealed class Pending(val createdAt: Instant) {
        class TimerDuration(at: Instant) : Pending(at)
        class NoteText(at: Instant) : Pending(at)
        class ConfirmClearNotes(at: Instant) : Pending(at)
        class ConfirmDeleteNote(at: Instant, val noteId: Long, val position: Int) : Pending(at)
        class ConfirmTap(at: Instant, val command: Command.TapTarget, val label: String) : Pending(at)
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
        val parsed = CommandParser.parse(text)
        if (parsed == Parsed.Unsupported && lm != null) {
            return resolveWithSmallLm(text)
        }
        return execute(parsed)
    }

    /**
     * Picks the first speech-recognition hypothesis the engine understands,
     * falling back to the top hypothesis if none match.
     */
    fun pickBestTranscript(candidates: List<String>): String? {
        val clean = candidates.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return null
        val waiting = pending
        if (waiting is Pending.ConfirmClearNotes || waiting is Pending.ConfirmDeleteNote || waiting is Pending.ConfirmTap) {
            return clean.firstOrNull { c ->
                val n = CommandParser.cleanAndNormalize(c)
                YES.matches(n) || NO.matches(n) || CANCEL.matches(n)
            } ?: clean.first()
        }
        if (waiting != null) return clean.first()
        return clean.firstOrNull { CommandParser.parse(it) != Parsed.Unsupported } ?: clean.first()
    }

    /** Forgets any open question and detaches the screen. A running timer is left running. */
    fun shutdown() {
        timers.detach()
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
            is Pending.ConfirmDeleteNote -> {
                if (YES.matches(norm)) {
                    pending = null
                    return deleteNote(waiting.noteId, waiting.position)
                }
                if (NO.matches(norm) || CANCEL.matches(norm)) {
                    pending = null
                    return ok("Okay, I kept the note.")
                }
                EngineReply(Outcome.NEEDS_CONFIRMATION, "Please say yes to delete note ${waiting.position}, or no to keep it.")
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
            is Pending.ConfirmTap -> {
                if (YES.matches(norm)) {
                    pending = null
                    return performTap(waiting.command)
                }
                if (NO.matches(norm) || CANCEL.matches(norm)) {
                    pending = null
                    return ok("Okay, I didn't tap \"${waiting.label}\".")
                }
                EngineReply(
                    Outcome.NEEDS_CONFIRMATION,
                    "Please say yes to tap \"${waiting.label}\", or no to cancel.",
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
        is Command.StartTimer -> startTimer(command.seconds, command.label)
        Command.CancelTimer -> cancelTimer()
        Command.TimerStatus -> timerStatus()
        is Command.SetVoiceReplies -> setVoiceReplies(command.on)
        is Command.ChangeSpeed -> changeSpeed(command.change)
        is Command.DeleteNote -> askToDeleteNote(command.position)
        is Command.ReadNote -> readNote(command.position)
        is Command.EditNote -> editNote(command.position, command.text)
        Command.CountNotes -> countNotes()
        is Command.Convert -> convert(command)
        is Command.DateShift -> dateShift(command)
        is Command.DaysUntil -> daysUntil(command)
        Command.FlipCoin -> ok(if (random.nextBoolean()) "Heads." else "Tails.")
        is Command.RollDie -> ok("You rolled a ${random.nextInt(1, command.sides + 1)}.")
        is Command.RandomNumber -> ok("Your number is ${random.nextLong(command.min, command.max + 1)}.")
        is Command.OpenApp -> openApp(command.appName)
        Command.ReadScreen -> readScreen()
        is Command.TapTarget -> tapTarget(command)
        is Command.TypeText -> typeText(command)
        Command.OpenControlSettings -> openControlSettings()
        is Command.DebugLmPrompt -> ok(buildLmPrompt(command.utterance), "Prompt is on screen.")
        is Command.DebugLmExec -> executeLmOutput(command.rawAction)
        Command.GoBack -> goBack()
        is Command.Scroll -> scrollScreen(command.down)
        Command.CheckIr -> checkIr()
        is Command.SetTvBrand -> setTvBrand(command.brand)
        is Command.SendTvIr -> sendTvIr(command)
        is Command.SendRawIr -> sendRawIr(command)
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

    private fun startTimer(seconds: Long, label: String? = null): EngineReply {
        if (seconds < DurationParser.MIN_SECONDS || seconds > DurationParser.MAX_SECONDS) {
            return failed("Timers can run from 1 second to 24 hours.")
        }
        if (label != null && label.length > MAX_NOTE_LENGTH) {
            return failed("That reminder is too long. Please keep it under $MAX_NOTE_LENGTH characters.")
        }
        if (timers.isRunning) {
            val left = timers.remainingSeconds()?.let { " (${DurationParser.humanize(it)} left)" }.orEmpty()
            return failed("A timer or reminder is already running$left. Say \"cancel timer\" first.")
        }
        val length = DurationParser.humanize(seconds)
        val started = timers.start(seconds, label) {
            val done = if (label == null) "Time's up! Your timer for $length is done." else "Time's up! Reminder: $label."
            asyncListener?.invoke(EngineReply(Outcome.SUCCESS, done))
        }
        if (!started) return failed("I couldn't start the timer, so none is running.")
        val set = if (label == null) "Timer set for $length." else "Okay, I'll remind you in $length: $label."
        val note = timers.limitation()
        return ok(if (note == null) set else "$set $note", set)
    }

    private fun cancelTimer(): EngineReply {
        val label = timers.currentLabel()
        if (!timers.cancel()) return ok("There's no timer running.")
        return ok(if (label == null) "Timer cancelled." else "Reminder cancelled.")
    }

    private fun timerStatus(): EngineReply {
        val left = timers.remainingSeconds() ?: return ok("There's no timer running.")
        if (left <= 0) return ok("The timer is about to go off.")
        val length = DurationParser.humanize(left)
        val label = timers.currentLabel()
        return ok(if (label == null) "About $length left on the timer." else "About $length left until your reminder: $label.")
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

    // ---------------------------------------------------------------- single notes

    private fun noteAt(position: Int): Note? = notes.all().getOrNull(position - 1)

    private fun noSuchNote(): EngineReply {
        val count = notes.all().size
        return failed(if (count == 0) "You have no notes." else "You only have ${plural(count, "note")}.")
    }

    private fun countNotes(): EngineReply {
        val count = notes.all().size
        return ok(if (count == 0) "You have no notes." else "You have ${plural(count, "note")}.")
    }

    private fun readNote(position: Int): EngineReply {
        val note = noteAt(position) ?: return noSuchNote()
        return ok("Note $position: \"${note.text}\"", "Note $position says: ${note.text}")
    }

    private fun editNote(position: Int, newText: String): EngineReply {
        if (newText.length > MAX_NOTE_LENGTH) {
            return failed("That note is too long. Notes can be up to $MAX_NOTE_LENGTH characters.")
        }
        val note = noteAt(position) ?: return noSuchNote()
        val changed = notes.update(note.id, newText) && notes.all().any { it.id == note.id && it.text == newText }
        if (!changed) return failed("I couldn't change that note.")
        return ok("Changed note $position from \"${note.text}\" to \"$newText\".", "Okay, note $position now says: $newText.")
    }

    private fun askToDeleteNote(position: Int?): EngineReply {
        val all = notes.all()
        if (all.isEmpty()) return ok("You have no notes to delete.")
        val index = position ?: all.size
        val note = noteAt(index) ?: return noSuchNote()
        pending = Pending.ConfirmDeleteNote(clock.instant(), note.id, index)
        return EngineReply(
            Outcome.NEEDS_CONFIRMATION,
            "Delete note $index: \"${note.text}\"? Say yes to confirm or no to keep it.",
        )
    }

    private fun deleteNote(id: Long, position: Int): EngineReply {
        if (!notes.remove(id) || notes.all().any { it.id == id }) return failed("I couldn't delete that note.")
        return ok("Deleted note $position.")
    }

    // ---------------------------------------------------------------- conversions and dates

    private fun convert(c: Command.Convert): EngineReply {
        val base = c.from.toBase(c.amount)
        if (c.from.category == UnitCategory.TEMPERATURE && base < -273.15 - 1e-9) {
            return failed("That's below absolute zero.")
        }
        val result = c.to.fromBase(base)
        if (!result.isFinite()) return failed("That number is too big for me.")
        val shownAmount = Calculator.format(c.amount)
        val shownResult = Calculator.format(result, 6)
        val fromName = if (shownAmount == "1") c.from.singular else c.from.plural
        val toName = if (shownResult == "1") c.to.singular else c.to.plural
        return ok("$shownAmount $fromName = $shownResult $toName", "$shownAmount $fromName is $shownResult $toName")
    }

    private fun today(): LocalDate = LocalDate.now(clock)

    private fun fullDate(date: LocalDate): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(date)

    private fun dateShift(c: Command.DateShift): EngineReply {
        val target = try {
            today().plus(c.amount, c.unit)
        } catch (e: DateTimeException) {
            return failed("That date is out of range.")
        }
        val shown = fullDate(target)
        if (c.word == "tomorrow") return ok("Tomorrow is $shown.")
        if (c.word == "yesterday") return ok("Yesterday was $shown.")
        val n = abs(c.amount)
        val name = when (c.unit) {
            ChronoUnit.DAYS -> "day"
            ChronoUnit.WEEKS -> "week"
            else -> "month"
        }
        val unit = if (n == 1L) name else "${name}s"
        return if (c.amount >= 0) ok("In $n $unit it will be $shown.") else ok("$n $unit ago it was $shown.")
    }

    private fun validDate(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (e: DateTimeException) {
            null
        }

    private fun daysUntil(c: Command.DaysUntil): EngineReply {
        val now = today()
        val target = if (c.year != null) {
            validDate(c.year, c.month, c.day)
        } else {
            // The next time this date comes round (it can take a few years for 29 February).
            (now.year..now.year + 8).firstNotNullOfOrNull { year ->
                validDate(year, c.month, c.day)?.takeIf { !it.isBefore(now) }
            }
        } ?: return failed("That date doesn't exist.")
        val days = ChronoUnit.DAYS.between(now, target)
        val shown = fullDate(target)
        return when {
            days == 0L -> ok("That's today.")
            days == 1L -> ok("There is 1 day until $shown.")
            days > 1L -> ok("There are $days days until $shown.")
            days == -1L -> ok("$shown was 1 day ago.")
            else -> ok("$shown was ${-days} days ago.")
        }
    }

    // ---------------------------------------------------------------- app control

    private fun openApp(appName: String): EngineReply {
        val launcher = apps ?: return failed("Opening other apps isn't connected yet.")
        val query = appName.trim()
        if (query.isEmpty()) return failed("Which app should I open?")
        if (query.length > MAX_APP_NAME_LENGTH) return failed("That app name is too long.")
        return when (val result = launcher.open(query)) {
            is AppLaunchResult.Opened -> ok("Opened ${result.displayName}.")
            is AppLaunchResult.NotFound -> failed("I couldn't find an app called \"${result.query}\".")
            is AppLaunchResult.Ambiguous -> {
                val names = result.matches.take(5).joinToString(", ")
                failed("I found more than one matching app: $names. Which one do you mean?")
            }
            is AppLaunchResult.Failed -> failed("I couldn't open that app (${result.reason}).")
        }
    }

    private fun readScreen(): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        if (!controller.isEnabled) return failed(ACCESSIBILITY_OFF_HINT)
        val elements = controller.readScreen()
        if (elements.isEmpty()) return ok("I can't see any clickable or editable items on screen right now.")
        val shown = elements.take(MAX_SCREEN_ELEMENTS_SHOWN)
        val lines = shown.map { e ->
            val tag = if (e.editable) " (input)" else ""
            "${e.id}. ${e.label}$tag"
        }
        val header = if (elements.size > shown.size) {
            "I see ${elements.size} items (showing first ${shown.size})"
        } else {
            "I see ${plural(elements.size, "item")} on screen"
        }
        return ok("$header:\n" + lines.joinToString("\n"), "$header.")
    }

    private fun tapTarget(command: Command.TapTarget): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        if (!controller.isEnabled) return failed(ACCESSIBILITY_OFF_HINT)
        val resolvedLabel = if (command.index != null) {
            controller.readScreen().firstOrNull { it.id == command.index }?.label
        } else {
            command.target.trim()
        }
        if (resolvedLabel != null && RISKY_TAP_LABEL.containsMatchIn(resolvedLabel)) {
            pending = Pending.ConfirmTap(clock.instant(), command, resolvedLabel)
            return EngineReply(
                Outcome.NEEDS_CONFIRMATION,
                "Tap \"$resolvedLabel\"? Say yes to confirm or no to cancel.",
            )
        }
        return performTap(command)
    }

    private fun performTap(command: Command.TapTarget): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        val result = if (command.index != null) {
            controller.clickById(command.index)
        } else {
            controller.clickByLabel(command.target)
        }
        return uiReply(result)
    }

    private fun typeText(command: Command.TypeText): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        if (command.text.length > MAX_NOTE_LENGTH) {
            return failed("That text is too long to type. Keep it under $MAX_NOTE_LENGTH characters.")
        }
        return uiReply(controller.typeInto(command.target, command.text))
    }

    private fun openControlSettings(): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        return if (controller.openSettings()) {
            ok("Opened Accessibility settings. Turn on Voice Companion App Control to allow screen actions.")
        } else {
            failed("I couldn't open Accessibility settings.")
        }
    }

    private fun goBack(): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        return uiReply(controller.goBack())
    }

    private fun scrollScreen(down: Boolean): EngineReply {
        val controller = ui ?: return failed("Screen control isn't connected yet.")
        return uiReply(controller.scroll(down))
    }

    private fun uiReply(result: UiActionResult): EngineReply = when (result) {
        is UiActionResult.Done -> ok(result.summary)
        UiActionResult.ServiceDisabled -> failed(ACCESSIBILITY_OFF_HINT)
        is UiActionResult.NotFound -> failed("I couldn't find \"${result.target}\" on screen.")
        is UiActionResult.Failed -> failed("I couldn't complete that action (${result.reason}).")
    }

    /** Builds the compact prompt for an external/async small LM using the current screen state. */
    fun buildLmPrompt(input: String): String {
        val screen = if (ui?.isEnabled == true) ui.readScreen() else emptyList()
        return SmallLmProtocol.buildPrompt(input, screen)
    }

    /** Executes one raw output line returned by a small LM using the engine's verified handlers. */
    fun executeLmOutput(rawOutput: String?): EngineReply = when (val action = SmallLmProtocol.parseAction(rawOutput)) {
        is LmAction.OpenApp -> openApp(action.appName)
        is LmAction.ClickId -> tapTarget(Command.TapTarget(action.id.toString(), action.id))
        is LmAction.ClickLabel -> tapTarget(Command.TapTarget(action.label, null))
        is LmAction.TypeText -> typeText(Command.TypeText(action.text, action.target))
        LmAction.ReadScreen -> readScreen()
        LmAction.GoBack -> goBack()
        is LmAction.Scroll -> scrollScreen(action.down)
        is LmAction.Clarify -> EngineReply(Outcome.NEEDS_INFO, action.question)
        LmAction.Unsupported -> EngineReply(Outcome.UNSUPPORTED, UNSUPPORTED_TEXT)
    }

    private fun resolveWithSmallLm(text: String): EngineReply {
        val resolver = lm ?: return EngineReply(Outcome.UNSUPPORTED, UNSUPPORTED_TEXT)
        val raw = runCatching { resolver.resolve(buildLmPrompt(text)) }.getOrNull()
        return executeLmOutput(raw)
    }

    // ---------------------------------------------------------------- IR blaster

    private fun checkIr(): EngineReply {
        val controller = ir ?: return failed("IR control isn't available on this device.")
        return if (controller.hasEmitter) {
            ok("IR blaster is ready. Default TV brand: ${controller.defaultBrand}.")
        } else {
            failed("This phone doesn't have a built-in IR blaster. You can still control a remote app using app control.")
        }
    }

    private fun setTvBrand(rawBrand: String): EngineReply {
        val controller = ir ?: return failed("IR control isn't available on this device.")
        val normalized = IrCodes.normalizeBrand(rawBrand)
            ?: return failed("I don't have built-in TV codes for \"$rawBrand\" yet. Supported brands: ${IrCodes.supportedBrands.joinToString(", ")}.")
        controller.defaultBrand = normalized
        return ok("Default TV brand set to $normalized.")
    }

    private fun sendTvIr(command: Command.SendTvIr): EngineReply {
        val controller = ir ?: return failed("IR control isn't available on this device.")
        val brand = command.brand ?: controller.defaultBrand
        val signal = IrCodes.tvSignal(brand, command.action)
            ?: return failed("No IR code for $brand TV ${command.action.spoken}.")
        return when (val result = controller.transmit(signal)) {
            IrResult.Sent -> ok("Sent ${brand.replaceFirstChar { it.uppercase() }} TV ${command.action.spoken}.")
            IrResult.NoEmitter -> failed("This phone doesn't have a built-in IR blaster.")
            is IrResult.Failed -> failed("Couldn't send IR signal (${result.reason}).")
        }
    }

    private fun sendRawIr(command: Command.SendRawIr): EngineReply {
        val controller = ir ?: return failed("IR control isn't available on this device.")
        val signal = IrCodes.parseRaw(command.frequencyHz, command.pattern)
            ?: return failed("Invalid IR pattern. Use frequency 20000-60000 Hz and positive microsecond pulses.")
        return when (val result = controller.transmit(signal)) {
            IrResult.Sent -> ok("Sent raw IR signal (${signal.frequencyHz} Hz, ${signal.pattern.size} pulses).")
            IrResult.NoEmitter -> failed("This phone doesn't have a built-in IR blaster.")
            is IrResult.Failed -> failed("Couldn't send IR signal (${result.reason}).")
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
        const val MAX_APP_NAME_LENGTH = 100
        private const val MAX_SCREEN_ELEMENTS_SHOWN = 12
        private const val ACCESSIBILITY_OFF_HINT =
            "App control is off. Say \"open accessibility settings\" and turn on Voice Companion App Control."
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
        private val RISKY_TAP_LABEL = Regex(
            "\\b(?:delete|remove|erase|uninstall|send|pay|buy|purchase|transfer|submit|reset|clear|order|checkout)\\b",
            RegexOption.IGNORE_CASE,
        )

        const val UNSUPPORTED_TEXT =
            "Sorry, I can't do that yet. I can tell the time and date, do maths and unit conversions, keep notes, " +
                "run timers and reminders, flip coins and roll dice, and change my voice settings. Say \"help\" for examples."

        const val HELP_TEXT = "Here is what I can do, with no internet needed:\n" +
            "\u2022 Time and date: \"what time is it\", \"what's the date\"\n" +
            "\u2022 Maths: \"what is 12 times 5\", \"20 percent of 150\"\n" +
            "\u2022 Notes: \"take a note buy milk\", \"read note 2\", \"change note 2 to buy bread\", \"delete note 2\", \"delete my notes\"\n" +
            "\u2022 Timer: \"set a timer for 5 minutes\", \"remind me in 10 minutes to call Mom\", \"how much time is left\", \"cancel the timer\"\n" +
            "\u2022 Convert: \"convert 5 km to miles\", \"how many cm in 3 inches\"\n" +
            "\u2022 Dates: \"what day is it in 10 days\", \"how many days until Christmas\"\n" +
            "\u2022 Chance: \"flip a coin\", \"roll a die\", \"pick a number between 1 and 10\"\n" +
            "\u2022 Apps: \"open calculator\", \"read screen\", \"tap Play\", \"type hello\"\n" +
            "\u2022 IR remote: \"check ir\", \"set tv brand to lg\", \"tv power\", \"tv volume up\", \"mute tv\"\n" +
            "\u2022 Voice: \"mute\", \"unmute\", \"speak faster\", \"speak slower\""

        const val HELP_SPOKEN =
            "I can tell you the time and date, do maths and unit conversions, keep notes, run timers and reminders, " +
                "flip coins, roll dice, and change how I speak. The examples are on the screen."
    }
}
