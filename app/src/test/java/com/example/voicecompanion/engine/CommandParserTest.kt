package com.example.voicecompanion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {
    private fun parse(s: String) = CommandParser.parse(s)

    private fun command(s: String): Command =
        (parse(s) as? Parsed.Ok)?.command ?: throw AssertionError("expected a command for \"$s\" but got ${parse(s)}")

    private fun assertUnsupported(s: String) = assertEquals("\"$s\"", Parsed.Unsupported, parse(s))

    @Test fun timeQuestions() {
        listOf(
            "what time is it", "What time is it?", "what's the time", "tell me the time", "current time",
            "time", "what is the time right now", "please tell me what time it is", "Hey, what time is it please",
            "do you have the time", "can you tell me the time",
        ).forEach { assertEquals(it, Command.GetTime, command(it)) }
    }

    @Test fun timeLookalikesAreNotTime() {
        listOf("what time is my meeting", "what time is it in tokyo", "set the time", "times").forEach(::assertUnsupported)
    }

    @Test fun dateQuestions() {
        listOf(
            "what's the date", "what is today's date", "today's date", "what day is it", "what day is it today",
            "what is today", "tell me the date", "what day of the week is it",
        ).forEach { assertEquals(it, Command.GetDate, command(it)) }
    }

    @Test fun sums() {
        listOf(
            "what is 12 times 5", "calculate 7 plus 8", "2+2", "twenty five divided by five",
            "what's 20 percent of 150", "how much is 9 minus 3", "what is 2 to the power of 8",
        ).forEach { assertTrue(it, command(it) is Command.Calculate) }
    }

    @Test fun nonSumsAreNotCalculated() {
        listOf("what is the capital of France", "what is 5", "5", "what is love", "tell me a joke").forEach(::assertUnsupported)
        assertTrue(parse("calculate banana") is Parsed.Invalid)
    }

    @Test fun takingNotes() {
        assertEquals(Command.CreateNote("buy milk"), command("take a note buy milk"))
        assertEquals(Command.CreateNote("Call Mom"), command("Take a note: Call Mom."))
        assertEquals(Command.CreateNote("the code is 1234"), command("make a note that the code is 1234"))
        assertEquals(Command.CreateNote("buy eggs"), command("note buy eggs"))
        assertEquals(Command.CreateNote("pick up kids"), command("write down pick up kids"))
        assertEquals(Command.CreateNote("milk"), command("add milk to my notes"))
        assertEquals(Command.CreateNote("Buy Milk"), command("take a note Buy Milk"))
    }

    @Test fun noteTextMayContainOtherCommands() {
        assertEquals(
            Command.CreateNote("set a timer for 5 minutes"),
            command("take a note set a timer for 5 minutes"),
        )
    }

    @Test fun noteWithoutTextAsksForIt() {
        assertEquals(Parsed.NeedsInfo(Missing.NOTE_TEXT), parse("take a note"))
        assertEquals(Parsed.NeedsInfo(Missing.NOTE_TEXT), parse("note"))
    }

    @Test fun readingAndClearingNotes() {
        listOf(
            "read my notes", "show my notes", "what are my notes", "what notes do i have",
            "do i have any notes", "list my notes",
        ).forEach { assertEquals(it, Command.ReadNotes(lastOnly = false), command(it)) }
        listOf("read my last note", "what is my latest note").forEach {
            assertEquals(it, Command.ReadNotes(lastOnly = true), command(it))
        }
        listOf("delete my notes", "clear all notes", "delete all my notes").forEach {
            assertEquals(it, Command.ClearNotes, command(it))
        }
    }

    @Test fun startingTimers() {
        assertEquals(Command.StartTimer(300), command("set a timer for 5 minutes"))
        assertEquals(Command.StartTimer(600), command("start a 10 minute timer"))
        assertEquals(Command.StartTimer(90), command("timer 90 seconds"))
        assertEquals(Command.StartTimer(300), command("5 minute timer"))
        assertEquals(Command.StartTimer(5400), command("set a timer for an hour and a half"))
        assertEquals(Command.StartTimer(1800), command("set me a timer for half an hour"))
        assertEquals(Command.StartTimer(5400), command("set a timer for 1 hour 30 minutes"))
        assertEquals(Command.StartTimer(300), command("Please set a timer for five minutes."))
    }

    @Test fun timerWithoutLengthAsksForIt() {
        listOf("set a timer", "timer", "start a timer", "set a timer for pasta").forEach {
            assertEquals(it, Parsed.NeedsInfo(Missing.TIMER_DURATION), parse(it))
        }
    }

    @Test fun timerStatusAndCancel() {
        listOf("cancel the timer", "stop my timer", "cancel timer").forEach {
            assertEquals(it, Command.CancelTimer, command(it))
        }
        listOf(
            "how much time is left", "how much time is left on the timer", "how long is left",
            "timer status", "is there a timer running",
        ).forEach { assertEquals(it, Command.TimerStatus, command(it)) }
    }

    @Test fun unusableTimersAreRejectedNotGuessed() {
        assertTrue(parse("set a timer for 0 minutes") is Parsed.Invalid)
        assertTrue(parse("set a timer for 25 hours") is Parsed.Invalid)
        assertTrue(parse("set a 5 minute timer for 10 minutes") is Parsed.Invalid)
        assertEquals(Parsed.Unsupported, parse("set a timer for 5 minutes and then call mom"))
    }

    @Test fun voiceSettings() {
        listOf("mute", "turn off the voice", "turn voice off", "disable voice replies").forEach {
            assertEquals(it, Command.SetVoiceReplies(false), command(it))
        }
        listOf("unmute", "turn on voice replies", "speak out loud").forEach {
            assertEquals(it, Command.SetVoiceReplies(true), command(it))
        }
        assertEquals(Command.ChangeSpeed(SpeedChange.FASTER), command("speak faster"))
        assertEquals(Command.ChangeSpeed(SpeedChange.SLOWER), command("speak a bit slower"))
        assertEquals(Command.ChangeSpeed(SpeedChange.SLOWER), command("talk more slowly"))
        assertEquals(Command.ChangeSpeed(SpeedChange.NORMAL), command("speak at normal speed"))
        assertEquals(Command.ChangeSpeed(SpeedChange.NORMAL), command("reset speech speed"))
    }

    @Test fun help() {
        listOf("help", "what can you do", "Help me", "can you help").forEach {
            assertEquals(it, Command.Help, command(it))
        }
    }

    @Test fun anythingElseIsUnsupported() {
        listOf("tell me a joke", "hello", "", "play music", "turn on the lights", "what is the weather").forEach(::assertUnsupported)
    }
}
