package com.example.voicecompanion.engine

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
    data class StartTimer(val seconds: Long) : Command()
    object CancelTimer : Command()
    object TimerStatus : Command()
    data class SetVoiceReplies(val on: Boolean) : Command()
    data class ChangeSpeed(val change: SpeedChange) : Command()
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

    const val CALC_HINT = "I couldn't understand that sum. Try something like \"calculate 12 times 5\"."

    // ---------------------------------------------------------------- parsing

    fun parse(input: String): Parsed {
        val cleaned = clean(input)
        if (cleaned.isEmpty()) return Parsed.Unsupported
        val norm = normalize(cleaned)

        // Notes first: the text of a note may contain any other command word.
        parseCreateNote(cleaned)?.let { return it }
        if (help.matches(norm)) return Parsed.Ok(Command.Help)
        if (readLastNote.matches(norm)) return Parsed.Ok(Command.ReadNotes(lastOnly = true))
        if (readNotes.matches(norm)) return Parsed.Ok(Command.ReadNotes(lastOnly = false))
        if (clearNotes.matches(norm)) return Parsed.Ok(Command.ClearNotes)

        parseTimer(norm)?.let { return it }

        if (muteVoice.any { it.matches(norm) }) return Parsed.Ok(Command.SetVoiceReplies(false))
        if (unmuteVoice.any { it.matches(norm) }) return Parsed.Ok(Command.SetVoiceReplies(true))
        if (faster.matches(norm)) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.FASTER))
        if (slower.matches(norm)) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.SLOWER))
        if (normalSpeed.any { it.matches(norm) }) return Parsed.Ok(Command.ChangeSpeed(SpeedChange.NORMAL))

        if (time.any { it.matches(norm) }) return Parsed.Ok(Command.GetTime)
        if (date.any { it.matches(norm) }) return Parsed.Ok(Command.GetDate)

        return parseCalculation(norm)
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
