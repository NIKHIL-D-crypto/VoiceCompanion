package com.example.voicecompanion.engine

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CommandEngineTest {
    private lateinit var clock: TestClock
    private lateinit var notes: FakeNoteStore
    private lateinit var timers: FakeTimerService
    private lateinit var settings: FakeSettings
    private lateinit var engine: CommandEngine

    @Before fun setUp() {
        clock = TestClock()
        notes = FakeNoteStore()
        timers = FakeTimerService()
        settings = FakeSettings()
        engine = CommandEngine(clock, notes, timers, settings, Locale.US)
    }

    private fun say(text: String) = engine.handle(text)

    // ---------------------------------------------------------------- time, date, sums

    @Test fun tellsTheTimeAndDate() {
        assertEquals("It's 3:45 PM.", say("what time is it").text.plainSpaces())
        assertEquals("Today is Tuesday, December 15, 2026.", say("what's the date").text)
    }

    @Test fun calculatesAndSpeaksSums() {
        val reply = say("what is 12 times 5")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertEquals("12 \u00D7 5 = 60", reply.text)
        assertEquals("12 times 5 is 60", reply.spoken)
        assertEquals("20% of 150 = 30", say("20 percent of 150").text.replace("what is ", ""))
    }

    @Test fun badSumsFailWithoutGuessing() {
        val reply = say("what is 1 divided by 0")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertEquals("I can't divide by zero.", reply.text)
        assertEquals(Outcome.FAILED, say("what is 5 plus").outcome)
    }

    // ---------------------------------------------------------------- notes

    @Test fun savesAndReadsNotes() {
        val saved = say("take a note buy milk")
        assertEquals(Outcome.SUCCESS, saved.outcome)
        assertEquals("Saved: \"buy milk\" (you now have 1 note).", saved.text)
        say("take a note call mom")
        assertEquals(listOf("buy milk", "call mom"), notes.all().map { it.text })
        assertEquals("You have 2 notes:\n1. buy milk\n2. call mom", say("read my notes").text)
        assertEquals("Your last note: \"call mom\"", say("read my last note").text)
    }

    @Test fun neverClaimsANoteWasSavedWhenItWasNot() {
        notes.failAdd = true
        val reply = say("take a note buy milk")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertFalse(reply.text.contains("Saved"))
        assertTrue(notes.all().isEmpty())
    }

    @Test fun asksWhatToWriteThenSaves() {
        val ask = say("take a note")
        assertEquals(Outcome.NEEDS_INFO, ask.outcome)
        assertEquals(Outcome.SUCCESS, say("buy milk").outcome)
        assertEquals(listOf("buy milk"), notes.all().map { it.text })
    }

    @Test fun noteQuestionCanBeCancelled() {
        say("take a note")
        assertEquals(Outcome.SUCCESS, say("cancel").outcome)
        assertTrue(notes.all().isEmpty())
        // The question is closed, so this is a normal request again.
        assertEquals(Outcome.UNSUPPORTED, say("buy milk").outcome)
    }

    @Test fun emptyNotesListIsHonest() {
        assertEquals("You have no notes.", say("read my notes").text)
        assertEquals("You have no notes to delete.", say("delete my notes").text)
        assertEquals(Outcome.UNSUPPORTED, say("yes").outcome)
    }

    @Test fun onlyTheLatestFiveNotesAreRead() {
        (1..7).forEach { say("take a note note$it") }
        val text = say("read my notes").text
        assertTrue(text.startsWith("You have 7 notes. Here are the latest 5:"))
        assertTrue(text.contains("3. note3"))
        assertTrue(text.contains("7. note7"))
        assertFalse(text.contains("2. note2"))
    }

    @Test fun deletingNotesNeedsAnExplicitYes() {
        say("take a note one")
        say("take a note two")
        val ask = say("delete my notes")
        assertEquals(Outcome.NEEDS_CONFIRMATION, ask.outcome)
        assertEquals(2, notes.all().size)

        val unclear = say("maybe")
        assertEquals(Outcome.NEEDS_CONFIRMATION, unclear.outcome)
        assertEquals(2, notes.all().size)

        val done = say("yes")
        assertEquals(Outcome.SUCCESS, done.outcome)
        assertEquals("Deleted 2 notes.", done.text)
        assertTrue(notes.all().isEmpty())
    }

    @Test fun decliningKeepsTheNotes() {
        say("take a note one")
        say("delete my notes")
        assertEquals("Okay, I kept your notes.", say("no").text)
        assertEquals(1, notes.all().size)
        // Confirmation is over: a later "yes" must not delete anything.
        say("yes")
        assertEquals(1, notes.all().size)
    }

    @Test fun staleConfirmationIsForgotten() {
        say("take a note one")
        say("delete my notes")
        clock.advanceSeconds(61)
        assertEquals(Outcome.UNSUPPORTED, say("yes").outcome)
        assertEquals(1, notes.all().size)
    }

    @Test fun failedDeleteIsReportedAsFailed() {
        say("take a note one")
        say("delete my notes")
        notes.failClear = true
        val reply = say("yes")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertEquals(1, notes.all().size)
    }

    @Test fun overlongNotesAreRejected() {
        val reply = say("take a note " + "x".repeat(CommandEngine.MAX_NOTE_LENGTH + 1))
        assertEquals(Outcome.FAILED, reply.outcome)
        assertTrue(notes.all().isEmpty())
    }

    // ---------------------------------------------------------------- timer

    @Test fun startsStatusesAndCancelsATimer() {
        val set = say("set a timer for 5 minutes")
        assertEquals(Outcome.SUCCESS, set.outcome)
        assertEquals("Timer set for 5 minutes.", set.text)
        assertEquals("Timer set for 5 minutes.", set.spoken)
        assertEquals(300L, timers.lastSeconds)

        timers.remaining = 200
        assertEquals("About 3 minutes and 20 seconds left on the timer.", say("how much time is left").text)

        val again = say("set a timer for 1 minute")
        assertEquals(Outcome.FAILED, again.outcome)
        assertEquals(300L, timers.lastSeconds)

        assertEquals("Timer cancelled.", say("cancel the timer").text)
        assertEquals("There's no timer running.", say("cancel the timer").text)
        assertEquals("There's no timer running.", say("how much time is left").text)
    }

    @Test fun finishedTimerTellsYouLater() {
        var heard: EngineReply? = null
        engine.asyncListener = { heard = it }
        say("set a timer for 5 minutes")
        timers.fire()
        assertEquals("Time's up! Your timer for 5 minutes is done.", heard?.text)
        assertEquals(Outcome.SUCCESS, heard?.outcome)
    }

    @Test fun asksForTheLengthOfATimer() {
        assertEquals(Outcome.NEEDS_INFO, say("set a timer").outcome)
        assertFalse(timers.running)

        val bare = say("5")
        assertEquals(Outcome.NEEDS_INFO, bare.outcome)
        assertFalse(timers.running)

        assertEquals(Outcome.SUCCESS, say("10 minutes").outcome)
        assertEquals(600L, timers.lastSeconds)
    }

    @Test fun timerQuestionCanBeAbandonedForAnotherCommand() {
        say("set a timer")
        val reply = say("what time is it")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertTrue(reply.text.startsWith("It's"))
        assertFalse(timers.running)
    }

    @Test fun timerQuestionCanBeCancelledOrRepeated() {
        say("set a timer")
        assertEquals(Outcome.NEEDS_INFO, say("blah blah").outcome)
        assertEquals("Okay, no timer.", say("never mind").text)
        assertFalse(timers.running)
    }

    @Test fun timerThatCannotStartIsNotReportedAsSet() {
        timers.failStart = true
        val reply = say("set a timer for 5 minutes")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertFalse(reply.text.startsWith("Timer set"))
    }

    @Test fun outOfRangeTimersAreRefused() {
        assertEquals(Outcome.FAILED, say("set a timer for 25 hours").outcome)
        assertEquals(Outcome.FAILED, say("set a timer for 0 seconds").outcome)
        assertFalse(timers.running)
    }

    // ---------------------------------------------------------------- settings

    @Test fun mutesAndUnmutesVoiceReplies() {
        assertEquals("Voice replies are off. I'll answer in text only.", say("mute").text)
        assertFalse(settings.voiceReplies)
        assertEquals("Voice replies are on.", say("unmute").text)
        assertTrue(settings.voiceReplies)
    }

    @Test fun changesSpeakingSpeedWithinLimits() {
        assertEquals("Okay, I'll speak faster (1.25\u00D7).", say("speak faster").text)
        assertEquals(1.25f, settings.speechRate)
        repeat(3) { say("speak faster") }
        assertEquals(2.0f, settings.speechRate)
        assertEquals("I'm already speaking as fast as I can (2\u00D7).", say("speak faster").text)

        say("speak at normal speed")
        assertEquals(1.0f, settings.speechRate)
        repeat(5) { say("speak slower") }
        assertEquals(0.5f, settings.speechRate)
        assertTrue(say("speak slower").text.startsWith("I'm already speaking as slowly"))
    }

    // ---------------------------------------------------------------- everything else

    @Test fun unsupportedRequestsChangeNothing() {
        val reply = say("tell me a joke")
        assertEquals(Outcome.UNSUPPORTED, reply.outcome)
        assertEquals(CommandEngine.UNSUPPORTED_TEXT, reply.text)
        assertTrue(notes.all().isEmpty())
        assertFalse(timers.running)
        assertTrue(settings.voiceReplies)
    }

    @Test fun helpListsTheCommands() {
        val reply = say("help")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertTrue(reply.text.contains("Timer"))
        assertTrue(reply.text.contains("Notes"))
    }

    @Test fun tooLongInputIsRefused() {
        assertEquals(Outcome.FAILED, say("a".repeat(CommandEngine.MAX_INPUT_LENGTH + 1)).outcome)
        assertEquals(Outcome.FAILED, say("   ").outcome)
    }

    @Test fun shutdownLeavesTheTimerRunningButDropsTheListener() {
        say("set a timer for 5 minutes")
        engine.asyncListener = { }
        engine.shutdown()
        assertTrue(timers.running)
        assertTrue(timers.detached)
        assertNull(engine.asyncListener)
    }

    @Test fun timerReplyPassesOnAnyLimitation() {
        timers.note = "(Allow notifications so it can ring when the app is closed.)"
        val reply = say("set a timer for 1 minute")
        assertEquals("Timer set for 1 minute. (Allow notifications so it can ring when the app is closed.)", reply.text)
        assertEquals("Timer set for 1 minute.", reply.spoken)
    }
}
