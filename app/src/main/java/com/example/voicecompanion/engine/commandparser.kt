package com.example.voicecompanion.engine

import java.time.temporal.ChronoUnit
import java.util.Locale

internal enum class SpeedChange { FASTER, SLOWER, NORMAL }

/** The detail the engine has to ask the user for. */
internal enum class Missing { NOTE_TEXT, TIMER_DURATION }

internal sealed class Command {
    object Help : Command()
    object GetTime : Command()
    object GetDate : Command()
    data class Calculate(val tokens: List<MathToken>) : Command()
    data class CreateNote(val text: String) : Command()
    data class ReadNotes(val lastOnly: Boolean) : Command()
    object ClearNotes : Command()
    data class StartTimer(val seconds: Long, val label: String? = null) : Command()
    object CancelTimer : Command()
    object TimerStatus : Command()
    data class SetVoiceReplies(val on: Boolean) : Command()
    data class ChangeSpeed(val change: SpeedChange) : Command()

    /** [position] is the note's number as read aloud; null means the last note. */
    data class DeleteNote(val position: Int?) : Command()
    data class ReadNote(val position: Int) : Command()
    data class EditNote(val position: Int, val text: String) : Command()
    object CountNotes : Command()
    data class Convert(val amount: Double, val from: UnitDef, val to: UnitDef) : Command()
    data class DateShift(val amount: Long, val unit: ChronoUnit, val word: String? = null) : Command()
    data class DaysUntil(val month: Int, val day: Int, val year: Int?) : Command()
    object FlipCoin : Command()
    data class RollDie(val sides: Int) : Command()
    data class RandomNumber(val min: Long, val max: Long) : Command()
    data class OpenApp(val appName: String) : Command()
    object ReadScreen : Command()
    data class TapTarget(val target: String, val index: Int? = null) : Command()
    data class TypeText(val text: String, val target: String? = null) : Command()
    object OpenControlSettings : Command()
    data class DebugLmPrompt(val utterance: String) : Command()
    data class DebugLmExec(val rawAction: String) : Command()
    object GoBack : Command()
    data class Scroll(val down: Boolean) : Command()
    object CheckIr : Command()
    data class SetTvBrand(val brand: String) : Command()
    data class SendTvIr(val action: IrAction, val brand: String? = null) : Command()
    data class SendRawIr(val frequencyHz: Int, val pattern: String) : Command()
}

internal sealed class Parsed {
    data class Ok(val command: Command) : Parsed()
    data class NeedsInfo(val missing: Missing) : Parsed()

    /** Understood as a request of a known kind, but unusable as written. */
    data class Invalid(val message: String) : Parsed()
    object Unsupported : Parsed()
}

/**
 * Turns what the user said or typed into a [Command]. Every pattern is anchored to the whole
 * sentence, so an unusual request is reported as unsupported instead of being guessed at.
 */
internal object CommandParser {
    private val ignoreCase = RegexOption.IGNORE_CASE

    private val leadingFillers = Regex(
        "^(?:please|hey|hi|hello|ok|okay|so|um|uh|well|voice companion|companion|" +
            "can you|could you|would you|will you|can i (?:please )?(?:have|get)|" +
            "i (?:want|need)(?: you to| to)?|i would like(?: you to| to)?|i'?d like(?: you to| to)?|" +
            "go ahead and|just)\\b[,]?\\s*",
        ignoreCase,
    )
    private val trailingFillers = Regex("\\s*,?\\s*(?:please|thanks|thank you)$", ignoreCase)
    private val trailingPunctuation = Regex("[.!?,;:]+$")

    /** Collapses spaces, drops end punctuation and polite filler, and keeps the original case. */
    fun clean(input: String): String {
        var s = input.trim().replace('\u2019', '\'').replace(Regex("\\s+"), " ")
        s = trailingPunctuation.replace(s, "").trim()
        var previous: String
        do {
            previous = s
            s = leadingFillers.replaceFirst(s, "")
            s = trailingFillers.replaceFirst(s, "")
            s = s.trim().trimStart(',', ' ')
        } while (s != previous)
        return s
    }

    /** Lower-case form used for matching: "What's the time?" becomes "what is the time". */
    fun normalize(cleaned: String): String {
        var n = cleaned.lowercase(Locale.ROOT)
        n = n.replace(Regex("\\b(?:whats|what's)\\b"), "what is")
        n = n.replace(Regex("\\b(?:hows|how's)\\b"), "how is")
        n = n.replace(Regex("\\b(?:thats|that's)\\b"), "that is")
        n = n.replace("'", "")
        return n.replace(Regex("\\s+"), " ").trim()
    }

    fun cleanAndNormalize(input: String): String = normalize(clean(input))

    // ---------------------------------------------------------------- patterns

    private val help = Regex(
        "^(?:help(?: me)?|what can you do(?: for me)?|what can i (?:say|ask)(?: you)?|what are your commands|" +
            "commands|show commands|list commands|what do you do|what are you able to do|how do i use you)$",
    )

    private val time = listOf(
        Regex("^(?:(?:tell|show|give) me )?what time (?:is it|it is)(?: (?:right )?now| currently)?$"),
        Regex("^(?:(?:tell|show|give) me )?(?:what is )?(?:the )?(?:(?:current|local) )?time(?: is it)?(?: (?:right )?now| currently)?$"),
        Regex("^(?:do you (?:have|know)|got) the time$"),
    )

    private val date = listOf(
        Regex("^(?:(?:tell|show|give) me )?(?:what is )?(?:the )?(?:todays? )?date(?: today)?$"),
        Regex("^(?:(?:tell|show|give) me )?(?:what|which) day (?:is it|is today|it is|of the week is it|of the week is today)(?: today)?$"),
        Regex("^what is (?:today|the day(?: today)?|todays day)$"),
    )

    private val createNoteWithText = listOf(
        Regex("^(?:take|make|create|add|write|save|start) (?:a |an |another )?(?:new )?note(?: to self)?(?:(?: that| saying| says| reading)\\b[:,]?\\s*|[:,]\\s*|\\s+)(.+)$", ignoreCase),
        Regex("^(?:note|jot down|write down|put down)(?: that)?[:,]?\\s+(.+)$", ignoreCase),
        Regex("^(?:add|put|save) (.+) (?:to|in|into|on) (?:my |the )?(?:notes?|note list)$", ignoreCase),
    )
    private val createNoteBare = Regex(
        "^(?:(?:take|make|create|add|write|start) (?:a |an |another )?(?:new )?note|note|(?:write|jot|put) (?:something )?down)$",
        ignoreCase,
    )
    private val readLastNote = Regex(
        "^(?:(?:read|show|tell me|give me|get)(?: me)?(?: my| the)?|what is(?: my| the)?) (?:last|latest|newest|most recent) note$",
    )
    private val readNotes = Regex(
        "^(?:(?:read|show|list|tell|give|get)(?: me)?(?: all)?(?: of)?(?: my| the)?|what are(?: all)?(?: of)?(?: my| the)?|do i have any|what) " +
            "(?:saved )?notes(?: do i have)?$",
    )
    private val clearNotes = Regex(
        "^(?:delete|clear|erase|remove|wipe|empty)(?: all)?(?: of)?(?: my| the)?(?: saved)? notes$",
    )

    private val countNotes = Regex("^(?:how many notes (?:do i have|are there|have i (?:saved|made|got))|count (?:my )?notes|number of notes)$")
    private val deleteLastNote = Regex("^(?:delete|remove|erase|clear) (?:my |the )?(?:last|latest|newest|most recent) note$")
    private val deleteNoteNumber = Regex("^(?:delete|remove|erase|clear) (?:my |the )?note (?:number )?(\\d+)$")
    private val readNoteNumber = Regex(
        "^(?:(?:read|show|tell me|what is)(?: me)?(?: my| the)? note (?:number )?(\\d+)|what does note (?:number )?(\\d+) say)$",
    )

    private val amountPattern = "(-?\\d+(?:\\.\\d+)?)"
    private val unitGroup = "(${Conversions.unitPattern})"
    private val convertShapes = listOf(
        Regex("^(?:convert|change|turn|translate) $amountPattern ?$unitGroup (?:to|into|in|as) $unitGroup$"),
        Regex("^(?:what is )?$amountPattern ?$unitGroup (?:to|into|in) $unitGroup$"),
    )
    private val howManyShape = Regex("^how many $unitGroup (?:are in|is in|are there in|in|is|are) $amountPattern ?$unitGroup$")
    private val aBeforeUnit = Regex("\\b(?:a|an) (?=(?:${Conversions.unitPattern})\\b)")
    const val CONVERT_HINT =
        "I can't convert that. I know length, weight, volume and temperature units, for example \"convert 5 km to miles\"."

    private const val DATE_PREFIX = "what (?:is the |will the |was the )?(?:day|date)(?: of the week)?(?: will it be| is it| was it| will be| be)?"
    private val shiftFuture = Regex("^$DATE_PREFIX in (\\d+|a|an) (days?|weeks?|months?)$")
    private val shiftFromNow = Regex("^$DATE_PREFIX (\\d+|a|an) (days?|weeks?|months?) from (?:now|today)$")
    private val shiftAgo = Regex("^$DATE_PREFIX (\\d+|a|an) (days?|weeks?|months?) ago$")
    private val tomorrow = Regex(
        "^(?:what (?:day|date) (?:is|will it be|will be) tomorrow|what is (?:the (?:date|day) )?tomorrow|" +
            "what is tomorrows (?:date|day)|tomorrows (?:date|day)|what will the (?:date|day) be tomorrow)$",
    )
    private val yesterday = Regex(
        "^(?:what (?:day|date) (?:was|is) yesterday|what (?:was|is) (?:the (?:date|day) )?yesterday|" +
            "what was yesterdays (?:date|day)|yesterdays (?:date|day)|what was the (?:date|day) yesterday)$",
    )
    private const val UNTIL = "how many days (?:until|till|to|before|are there until|are left until|are left till)"
    private val daysUntilDate = Regex(
        "^$UNTIL (?:the )?(?:(${DatePhrases.monthPattern}) (\\d{1,2})(?:st|nd|rd|th)?|" +
            "(\\d{1,2})(?:st|nd|rd|th)? of (${DatePhrases.monthPattern}))(?:,? (\\d{4}))?$",
    )
    private val daysUntilHoliday = Regex("^$UNTIL (?:the )?(${DatePhrases.holidayPattern})$")

    private val coin = Regex("^(?:(?:flip|toss) (?:a |the )?coin(?: for me)?|heads or tails)$")
    private val dieShapes = listOf(
        Regex("^roll (?:a |an |the )?(?:(\\d+)[ -]sided )?(?:die|dice)$"),
        Regex("^roll (?:a |an )?d(\\d+)$"),
        Regex("^roll (?:a |an |the )?(?:die|dice) with (\\d+) sides$"),
    )
    private val randomNumber = Regex(
        "^(?:(?:pick|choose|generate|give me|think of)(?: me)?(?: a)?(?: random)?|random|a random) number (?:between|from) (-?\\d+) (?:and|to) (-?\\d+)$",
    )

    private val editNote = Regex(
        "^(?:change|edit|update|replace|rewrite) note (?:number )?(.+?) (?:to|with|so it says|saying)[:,]? (.+)$",
        ignoreCase,
    )

    private const val REMINDER_START = "(?:remind me|set (?:a )?reminder|create (?:a )?reminder|make (?:a )?reminder)"
    private val remindIn = Regex("^$REMINDER_START (?:in|after|for) (.+?) (?:to|that|about) (.+)$", ignoreCase)
    private val remindTo = Regex("^remind me (?:to|that|about) (.+) (?:in|after) (.+)$", ignoreCase)
    private val remindAny = Regex("^$REMINDER_START\\b", ignoreCase)
    private val cancelReminder = Regex("^(?:cancel|stop|delete|clear|remove)(?: all)?(?: the| my)? reminders?$")
    private val reminderStatus = Regex(
        "^(?:how (?:much )?(?:time|long)(?: is| is there)?(?: left| remaining)?(?: on| until| for| before)?(?: the| my)? reminder|" +
            "(?:when is|what is|check|show)(?: the| my)? (?:next )?reminder)$",
    )
    const val REMINDER_HINT =
        "I can set a reminder for a length of time, like \"remind me in 10 minutes to call Mom\". I can't do times of day yet."

    private val timerWord = Regex("\\btimers?\\b")
    private val timeLeftNoTimer = Regex(
        "^(?:how (?:much )?(?:time|long)(?: is| is there)?|time) (?:left|remaining)$",
    )
    private val cancelTimer = Regex(
        "^(?:cancel|stop|delete|clear|remove|end|abort|dismiss|kill|turn off|switch off)(?: all)?(?: the| my| that| this| current)?(?: running| active)? timers?$",
    )
    private val timerStatus = listOf(
        Regex("^how (?:much )?(?:time|long) (?:is )?(?:there )?(?:left|remaining)(?: on| in| for)?(?: the| my)? timer$"),
        Regex("^(?:check|show|what is)(?: the| my)? timer(?: status)?$"),
        Regex("^timer status$"),
        Regex("^(?:is|do i have)(?: the| my| a| there a)? timer(?: running| set| active)?$"),
        Regex("^how is (?:the|my) timer(?: doing)?$"),
        Regex("^what is left on (?:the|my) timer$"),
    )
    private val startTimerVerb = Regex("^(?:set|start|begin|create|make|run)\\b")
    private val startTimerShape = Regex(
        "^(?:(?:set|start|begin|create|make|run)(?: me)?(?: up)?\\s+)?(?:(?:a|an|the|my)\\s+)?(?:<d>\\s+)?timer(?:\\s+(?:for|of))?(?:\\s+<d>)?$",
    )

    private val muteVoice = listOf(
        Regex("^mute(?: yourself| the voice| voice replies| spoken replies)?$"),
        Regex("^(?:turn|switch) off (?:the |your |my )?(?:voice(?: replies)?|spoken replies|speech|speaking|talking)$"),
        Regex("^(?:turn|switch) (?:the |your )?(?:voice(?: replies)?|spoken replies) off$"),
        Regex("^disable (?:the |your )?(?:voice(?: replies)?|spoken replies)$"),
        Regex("^(?:reply|answer|respond) (?:in text only|with text only|silently)$"),
    )
    private val unmuteVoice = listOf(
        Regex("^unmute(?: yourself| the voice| voice replies| spoken replies)?$"),
        Regex("^(?:turn|switch) on (?:the |your |my )?(?:voice(?: replies)?|spoken replies|speech|speaking|talking)$"),
        Regex("^(?:turn|switch) (?:the |your )?(?:voice(?: replies)?|spoken replies) on$"),
        Regex("^enable (?:the |your )?(?:voice(?: replies)?|spoken replies)$"),
        Regex("^(?:speak|talk|reply|answer|respond) (?:out loud|aloud)(?: again)?$"),
    )
    private val faster = Regex(
        "^(?:speak|talk|read|reply|answer|go)(?: a bit| a little| much| even| way)? (?:faster|quicker|more quickly)$",
    )
    private val slower = Regex(
        "^(?:speak|talk|read|reply|answer|go)(?: a bit| a little| much| even| way)? (?:slower|more slowly)$",
    )
    private val normalSpeed = listOf(
        Regex("^(?:speak|talk|read)(?: at)? (?:a )?(?:normal|default|regular|standard) (?:speed|pace|rate)$"),
        Regex("^(?:speak|talk) normally$"),
        Regex("^reset(?: your| the)?(?: speech| voice)? (?:speed|pace|rate)$"),
    )

    private val explicitCalcPrefix = Regex("^(?:calculate|compute|evaluate|solve|work out|figure out|how much is|how much are|calc)\\s+")
    private val implicitCalcPrefix = Regex("^(?:what is|what are|what does|tell me|give me|find)\\s+")
    private val calcSuffix = Regex("\\s+(?:equals?|is)$")

    private val lmPrompt = Regex("^lm prompt (.+)$", ignoreCase)
    private val lmExec = Regex("^lm exec (.+)$", ignoreCase)
    private val lmBare = Regex("^lm(?: prompt| exec)?$", ignoreCase)

    private val goBack = Regex("^(?:go|press|navigate) back$")
    private val scrollDown = Regex("^scroll down$")
    private val scrollUp = Regex("^scroll up$")
    private val readScreen = Regex(
        "^(?:read|show|list|scan)(?: the)? screen$|^what is on(?: the)? screen$",
    )
    private val openControlSettings = Regex(
        "^(?:open|show|enable)(?: the)? (?:accessibility|app control)(?: settings)?$",
    )
    private val tapTarget = Regex(
        "^(?:tap|click|press)(?: on)?(?: button| item| number)? (.+)$",
        ignoreCase,
    )
    private val tapBare = Regex("^(?:tap|click|press)$", ignoreCase)
    private val typeInto = Regex("^(?:type|enter) (.+?) (?:in|into) (.+)$", ignoreCase)
    private val typePlain = Regex("^(?:type|enter) (.+)$", ignoreCase)
    private val typeBare = Regex("^(?:type|enter)$", ignoreCase)

    private val openApp = Regex(
        "^(?:open|launch)(?: the)?(?: app)? (.+?)(?: app)?$",
        ignoreCase,
    )
    private val openAppBare = Regex("^(?:open|launch)(?: (?:an?|the) app)?$", ignoreCase)

    private val checkIr = Regex(
        "^(?:check|test)(?: my| the)? ir(?: blaster)?$|^ir status$|" +
            "^(?:do i have|does(?: my| this)? phone have|has)(?: an?)? ir(?: blaster| emitter)?$",
    )
    private val setTvBrand = Regex(
        "^(?:(?:set|change)(?: my| the)? tv(?: brand)?(?: to)?|my tv is) (?:a )?([a-z0-9]+)(?: tv)?$|" +
            "^use (?:a )?([a-z0-9]+) tv$",
    )
    private val irRaw = Regex("^ir raw (\\d+) (.+)$", ignoreCase)
    private val tvBrandPrefix = "(?:(samsung|lg|sony|xiaomi|xiomi|mi|redmi) )?"
    private val tvPower = Regex(
        "^(?:(?:turn|switch) (?:on|off)(?: the| my)? ${tvBrandPrefix}tv|" +
            "(?:turn|switch)(?: the| my)? ${tvBrandPrefix}tv (?:on|off)|" +
            "${tvBrandPrefix}tv (?:power|on|off))$",
    )
    private val tvVolUp = Regex(
        "^(?:${tvBrandPrefix}tv (?:volume up|vol up|louder)|" +
            "(?:volume up|vol up|turn up(?: the)? volume|increase(?: the)? volume) (?:on )?(?:the |my )?${tvBrandPrefix}tv)$",
    )
    private val tvVolDown = Regex(
        "^(?:${tvBrandPrefix}tv (?:volume down|vol down|quieter|lower)|" +
            "(?:volume down|vol down|turn down(?: the)? volume|decrease(?: the)? volume|lower(?: the)? volume) (?:on )?(?:the |my )?${tvBrandPrefix}tv)$",
    )
    private val tvMute = Regex(
        "^(?:${tvBrandPrefix}tv (?:mute|unmute)|(?:mute|unmute)(?: the| my)? ${tvBrandPrefix}tv)$",
    )
    private val tvChUp = Regex(
        "^(?:${tvBrandPrefix}tv (?:channel up|ch up|next channel)|" +
            "(?:channel up|ch up|next channel) (?:on )?(?:the |my )?${tvBrandPrefix}tv)$",
    )
    private val tvChDown = Regex(
        "^(?:${tvBrandPrefix}tv (?:channel down|ch down|previous channel|prev channel)|" +
            "(?:channel down|ch down|previous channel|prev channel) (?:on )?(?:the |my )?${tvBrandPrefix}tv)$",
    )
    private val tvInput = Regex(
        "^(?:${tvBrandPrefix}tv (?:input|source|hdmi)|" +
            "(?:change|switch)(?: the| my)? ${tvBrandPrefix}tv (?:input|source))$",
    )

    const val CALC_HINT = "I couldn't understand that sum. Try something like \"calculate 12 times 5\"."

    // ---------------------------------------------------------------- parsing

    fun parse(input: String): Parsed {
        val cleaned = clean(input)
        if (cleaned.isEmpty()) return Parsed.Unsupported
        val norm = normalize(cleaned)

        // Notes first: the text of a note may contain any other command word.
        parseCreateNote(cleaned)?.let { return it }
        parseEditNote(cleaned)?.let { return it }
        parseReminder(cleaned, norm)?.let { return it }
        if (help.matches(norm)) return Parsed.Ok(Command.Help)
        if (readLastNote.matches(norm)) return Parsed.Ok(Command.ReadNotes(lastOnly = true))
        if (readNotes.matches(norm)) return Parsed.Ok(Command.ReadNotes(lastOnly = false))
        if (clearNotes.matches(norm)) return Parsed.Ok(Command.ClearNotes)
        parseNoteExtras(norm)?.let { return it }

        parseTimer(norm)?.let { return it }

        if (muteVoice.any { it.matches(norm) }) return Parsed.Ok(Command.SetVoiceReplies(false))
        if (unmuteVoice.any { it.matches(norm) }) return Parsed.Ok(Command.SetVoiceReplies(true))
        if (faster.matches(norm)) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.FASTER))
        if (slower.matches(norm)) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.SLOWER))
        if (normalSpeed.any { it.matches(norm) }) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.NORMAL))

        if (time.any { it.matches(norm) }) return Parsed.Ok(Command.GetTime)
        if (date.any { it.matches(norm) }) return Parsed.Ok(Command.GetDate)

        parseConversion(norm)?.let { return it }
        parseDates(norm)?.let { return it }
        parseRandom(norm)?.let { return it }
        parseLmDebug(cleaned)?.let { return it }
        parseIr(cleaned, norm)?.let { return it }
        parseScreenControl(cleaned, norm)?.let { return it }
        parseOpenApp(cleaned)?.let { return it }

        return parseCalculation(norm)
    }

    private fun position(text: String): Parsed.Invalid? =
        if (text.toIntOrNull()?.let { it in 1..100_000 } == true) null else Parsed.Invalid("That note number isn't valid.")

    private fun parseNoteExtras(norm: String): Parsed? {
        if (countNotes.matches(norm)) return Parsed.Ok(Command.CountNotes)
        if (deleteLastNote.matches(norm)) return Parsed.Ok(Command.DeleteNote(null))
        val numbered = NumberWords.replaceWords(norm)
        deleteNoteNumber.matchEntire(numbered)?.let {
            val n = it.groupValues[1]
            return position(n) ?: Parsed.Ok(Command.DeleteNote(n.toInt()))
        }
        readNoteNumber.matchEntire(numbered)?.let {
            val n = it.groupValues[1].ifEmpty { it.groupValues[2] }
            return position(n) ?: Parsed.Ok(Command.ReadNote(n.toInt()))
        }
        return null
    }

    private fun parseConversion(norm: String): Parsed? {
        var s = NumberWords.replaceWords(norm)
        s = s.replace(Regex("\\b(?:minus|negative) (?=\\d)"), "-")
        s = s.replace(Regex("\\bfl\\.? ?oz\\b|\\bfluid ounces?\\b"), "floz")
        s = s.replace(Regex("\\b(?:degrees?|deg) "), "")
        s = aBeforeUnit.replace(s, "1 ")
        for (shape in convertShapes) {
            val m = shape.matchEntire(s) ?: continue
            return conversion(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }
        howManyShape.matchEntire(s)?.let { return conversion(it.groupValues[2], it.groupValues[3], it.groupValues[1]) }
        return if (s.startsWith("convert ")) Parsed.Invalid(CONVERT_HINT) else null
    }

    private fun conversion(amountText: String, fromName: String, toName: String): Parsed {
        val amount = amountText.toDouble()
        if (!amount.isFinite()) return Parsed.Invalid("That number is too big for me.")
        val from = Conversions.lookup(fromName) ?: return Parsed.Unsupported
        val to = Conversions.lookup(toName) ?: return Parsed.Unsupported
        if (from.category != to.category) {
            return Parsed.Invalid("I can't convert ${from.category.label} to ${to.category.label}.")
        }
        return Parsed.Ok(Command.Convert(amount, from, to))
    }

    private fun parseDates(norm: String): Parsed? {
        if (tomorrow.matches(norm)) return Parsed.Ok(Command.DateShift(1, ChronoUnit.DAYS, "tomorrow"))
        if (yesterday.matches(norm)) return Parsed.Ok(Command.DateShift(-1, ChronoUnit.DAYS, "yesterday"))
        val numbered = NumberWords.replaceWords(norm)
        for ((shape, sign) in listOf(shiftFuture to 1L, shiftFromNow to 1L, shiftAgo to -1L)) {
            val m = shape.matchEntire(numbered) ?: continue
            val amount = if (m.groupValues[1] == "a" || m.groupValues[1] == "an") 1L else m.groupValues[1].toLongOrNull()
            if (amount == null || amount > 100_000) return Parsed.Invalid("That's too far away for me.")
            val unit = when (m.groupValues[2][0]) {
                'd' -> ChronoUnit.DAYS
                'w' -> ChronoUnit.WEEKS
                else -> ChronoUnit.MONTHS
            }
            return Parsed.Ok(Command.DateShift(sign * amount, unit))
        }
        daysUntilHoliday.matchEntire(norm)?.let {
            val (month, day) = DatePhrases.holidays.getValue(it.groupValues[1])
            return Parsed.Ok(Command.DaysUntil(month, day, null))
        }
        daysUntilDate.matchEntire(norm)?.let {
            val g = it.groupValues
            val month = DatePhrases.months.getValue(g[1].ifEmpty { g[4] })
            val day = (g[2].ifEmpty { g[3] }).toInt()
            return Parsed.Ok(Command.DaysUntil(month, day, g[5].ifEmpty { null }?.toInt()))
        }
        return null
    }

    private fun parseRandom(norm: String): Parsed? {
        if (coin.matches(norm)) return Parsed.Ok(Command.FlipCoin)
        val numbered = NumberWords.replaceWords(norm)
        for (shape in dieShapes) {
            val m = shape.matchEntire(numbered) ?: continue
            val sides = m.groupValues[1].ifEmpty { "6" }.toIntOrNull()
            if (sides == null || sides !in 2..1000) return Parsed.Invalid("A die needs between 2 and 1000 sides.")
            return Parsed.Ok(Command.RollDie(sides))
        }
        randomNumber.matchEntire(numbered)?.let {
            val low = it.groupValues[1].toLongOrNull()
            val high = it.groupValues[2].toLongOrNull()
            val limit = 1_000_000_000L
            if (low == null || high == null || low < -limit || high > limit) {
                return Parsed.Invalid("Please use numbers between -1000000000 and 1000000000.")
            }
            if (low > high) return Parsed.Invalid("The first number should be the smaller one.")
            return Parsed.Ok(Command.RandomNumber(low, high))
        }
        return null
    }

    private fun parseEditNote(cleaned: String): Parsed? {
        val m = editNote.matchEntire(cleaned) ?: return null
        val position = NumberWords.replaceWords(m.groupValues[1].lowercase(Locale.ROOT)).trim().toIntOrNull()
        if (position == null || position !in 1..100_000) return Parsed.Invalid("That note number isn't valid.")
        val text = m.groupValues[2].trim().trimEnd('.', '!').trim()
        if (text.isEmpty()) return Parsed.Invalid("What should the note say?")
        return Parsed.Ok(Command.EditNote(position, text))
    }

    private fun parseReminder(cleaned: String, norm: String): Parsed? {
        if (cancelReminder.matches(norm)) return Parsed.Ok(Command.CancelTimer)
        if (reminderStatus.matches(norm)) return Parsed.Ok(Command.TimerStatus)
        if (!remindAny.containsMatchIn(cleaned)) return null
        remindIn.matchEntire(cleaned)?.let { return reminder(it.groupValues[1], it.groupValues[2]) }
        remindTo.matchEntire(cleaned)?.let { return reminder(it.groupValues[2], it.groupValues[1]) }
        return Parsed.Invalid(REMINDER_HINT)
    }

    private fun reminder(whenText: String, labelText: String): Parsed {
        val found = DurationParser.extract(whenText.lowercase(Locale.ROOT))
        val label = labelText.trim().trimEnd('.', '!').trim()
        if (found == null || found.rest != DurationParser.MARKER || found.count != 1 || label.isEmpty()) {
            return Parsed.Invalid(REMINDER_HINT)
        }
        if (found.seconds < DurationParser.MIN_SECONDS || found.seconds > DurationParser.MAX_SECONDS) {
            return Parsed.Invalid("Reminders can be from 1 second to 24 hours away.")
        }
        return Parsed.Ok(Command.StartTimer(found.seconds, label))
    }

    private fun parseCreateNote(cleaned: String): Parsed? {
        for (pattern in createNoteWithText) {
            val match = pattern.matchEntire(cleaned) ?: continue
            val body = match.groupValues[1].trim().trimEnd('.', '!').trim()
            return if (body.isEmpty()) Parsed.NeedsInfo(Missing.NOTE_TEXT) else Parsed.Ok(Command.CreateNote(body))
        }
        if (createNoteBare.matches(cleaned)) return Parsed.NeedsInfo(Missing.NOTE_TEXT)
        return null
    }

    private fun parseTimer(norm: String): Parsed? {
        if (!timerWord.containsMatchIn(norm)) {
            return if (timeLeftNoTimer.matches(norm)) Parsed.Ok(Command.TimerStatus) else null
        }
        if (cancelTimer.matches(norm)) return Parsed.Ok(Command.CancelTimer)
        if (timerStatus.any { it.matches(norm) }) return Parsed.Ok(Command.TimerStatus)

        val found = DurationParser.extract(norm)
        if (found == null) {
            // "set a timer", "timer", "start a timer for pasta": a timer was asked for but no length given.
            val bareTimer = Regex("^(?:(?:a|an|the|my)\\s+)?timer$").matches(norm)
            return if (bareTimer || startTimerVerb.containsMatchIn(norm)) Parsed.NeedsInfo(Missing.TIMER_DURATION) else null
        }
        if (!startTimerShape.matches(found.rest)) return Parsed.Unsupported
        if (found.count > 1) return Parsed.Invalid("I found two lengths of time. Which one should the timer use?")
        if (found.seconds < DurationParser.MIN_SECONDS || found.seconds > DurationParser.MAX_SECONDS) {
            return Parsed.Invalid("Timers can run from 1 second to 24 hours.")
        }
        return Parsed.Ok(Command.StartTimer(found.seconds))
    }

    private fun parseLmDebug(cleaned: String): Parsed? {
        if (lmBare.matches(cleaned)) return Parsed.Invalid("Use \"lm prompt <text>\" or \"lm exec <ACTION>\".")
        lmPrompt.matchEntire(cleaned)?.let { m ->
            val utterance = m.groupValues[1].trim()
            return if (utterance.isEmpty()) {
                Parsed.Invalid("Use \"lm prompt <text>\".")
            } else {
                Parsed.Ok(Command.DebugLmPrompt(utterance))
            }
        }
        lmExec.matchEntire(cleaned)?.let { m ->
            val raw = m.groupValues[1].trim()
            return if (raw.isEmpty()) {
                Parsed.Invalid("Use \"lm exec <ACTION>\".")
            } else {
                Parsed.Ok(Command.DebugLmExec(raw))
            }
        }
        return null
    }

    private fun parseScreenControl(cleaned: String, norm: String): Parsed? {
        if (readScreen.matches(norm)) return Parsed.Ok(Command.ReadScreen)
        if (goBack.matches(norm)) return Parsed.Ok(Command.GoBack)
        if (scrollDown.matches(norm)) return Parsed.Ok(Command.Scroll(down = true))
        if (scrollUp.matches(norm)) return Parsed.Ok(Command.Scroll(down = false))
        if (openControlSettings.matches(norm)) return Parsed.Ok(Command.OpenControlSettings)
        if (tapBare.matches(cleaned)) return Parsed.Invalid("What should I tap?")
        tapTarget.matchEntire(cleaned)?.let { m ->
            val raw = m.groupValues[1].trim().trimEnd('.', '!').trim()
            if (raw.isEmpty()) return Parsed.Invalid("What should I tap?")
            val numbered = NumberWords.replaceWords(raw.lowercase(Locale.ROOT)).trim().toIntOrNull()
            val index = numbered?.takeIf { it in 1..500 }
            return Parsed.Ok(Command.TapTarget(raw, index))
        }
        if (typeBare.matches(cleaned)) return Parsed.Invalid("What should I type?")
        typeInto.matchEntire(cleaned)?.let { m ->
            val text = m.groupValues[1].trim()
            val target = m.groupValues[2].trim().trimEnd('.', '!').trim()
            if (text.isEmpty() || target.isEmpty()) return Parsed.Invalid("What should I type and where?")
            return Parsed.Ok(Command.TypeText(text, target))
        }
        typePlain.matchEntire(cleaned)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isEmpty()) return Parsed.Invalid("What should I type?")
            return Parsed.Ok(Command.TypeText(text, null))
        }
        return null
    }

    private fun parseIr(cleaned: String, norm: String): Parsed? {
        if (checkIr.matches(norm)) return Parsed.Ok(Command.CheckIr)
        irRaw.matchEntire(cleaned)?.let { m ->
            val freq = m.groupValues[1].toIntOrNull()
                ?: return Parsed.Invalid("Invalid IR frequency. Try: ir raw 38000 9000,4500,560,560")
            return Parsed.Ok(Command.SendRawIr(freq, m.groupValues[2].trim()))
        }
        setTvBrand.matchEntire(norm)?.let { m ->
            val brand = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return Parsed.Ok(Command.SetTvBrand(brand))
        }
        fun tvMatch(regex: Regex, action: IrAction): Parsed? {
            val m = regex.matchEntire(norm) ?: return null
            val brand = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            return Parsed.Ok(Command.SendTvIr(action, brand))
        }
        tvMatch(tvPower, IrAction.POWER)?.let { return it }
        tvMatch(tvVolUp, IrAction.VOLUME_UP)?.let { return it }
        tvMatch(tvVolDown, IrAction.VOLUME_DOWN)?.let { return it }
        tvMatch(tvMute, IrAction.MUTE)?.let { return it }
        tvMatch(tvChUp, IrAction.CHANNEL_UP)?.let { return it }
        tvMatch(tvChDown, IrAction.CHANNEL_DOWN)?.let { return it }
        tvMatch(tvInput, IrAction.INPUT)?.let { return it }
        return null
    }

    private fun parseOpenApp(cleaned: String): Parsed? {
        if (openAppBare.matches(cleaned)) return Parsed.Invalid("Which app should I open?")
        val m = openApp.matchEntire(cleaned) ?: return null
        val name = m.groupValues[1].trim().trimEnd('.', '!').trim()
        if (name.isEmpty()) return Parsed.Invalid("Which app should I open?")
        return Parsed.Ok(Command.OpenApp(name))
    }

    private fun parseCalculation(norm: String): Parsed {
        var s = norm
        var explicit = false
        var guard = 0
        while (guard++ < 3) {
            val e = explicitCalcPrefix.find(s)
            if (e != null) {
                explicit = true
                s = s.substring(e.range.last + 1).trim()
                continue
            }
            val i = implicitCalcPrefix.find(s)
            if (i != null) {
                s = s.substring(i.range.last + 1).trim()
                continue
            }
            break
        }
        s = calcSuffix.replace(s, "")
        val tokens = Calculator.tokenize(s)
        if (tokens == null || !Calculator.hasOperator(tokens)) {
            return if (explicit) Parsed.Invalid(CALC_HINT) else Parsed.Unsupported
        }
        return Parsed.Ok(Command.Calculate(tokens))
    }
}