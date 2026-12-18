package com.example.voicecompanion.engine

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReminderEditTest {
    private lateinit var notes: FakeNoteStore
    private lateinit var timers: FakeTimerService
    private lateinit var engine: CommandEngine

    @Before fun setUp() {
        notes = FakeNoteStore()
        timers = FakeTimerService()
        engine = CommandEngine(TestClock(), notes, timers, FakeSettings(), Locale.US)
    }

    private fun say(text: String) = engine.handle(text)
    private fun text(s: String) = say(s).text

    // ---------------------------------------------------------------- reminders

    @Test fun setsRemindersInEitherWordOrder() {
        assertEquals("Okay, I'll remind you in 10 minutes: call Mom.", text("remind me in 10 minutes to call Mom"))
        assertEquals(600L, timers.lastSeconds)
        assertEquals("call Mom", timers.lastLabel)
        timers.cancel()

        assertEquals("Okay, I'll remind you in 10 minutes: call Mom.", text("remind me to call Mom in 10 minutes"))
        timers.cancel()

        text("Please remind me in an hour and a half to take the cake out")
        assertEquals(5400L, timers.lastSeconds)
        assertEquals("take the cake out", timers.lastLabel)
        timers.cancel()

        text("set a reminder for 5 minutes to stretch")
        assertEquals(300L, timers.lastSeconds)
        assertEquals("stretch", timers.lastLabel)
    }

    @Test fun reminderKeepsTheCaseAndWordsYouSaid() {
        text("remind me in two minutes to Call Dr. Rao about the X-ray")
        assertEquals(120L, timers.lastSeconds)
        assertEquals("Call Dr. Rao about the X-ray", timers.lastLabel)
    }

    @Test fun reminderSpeaksWithoutTheNote() {
        timers.note = "(Allow notifications so it can ring when the app is closed.)"
        val reply = say("remind me in 1 minute to stand up")
        assertEquals("Okay, I'll remind you in 1 minute: stand up. (Allow notifications so it can ring when the app is closed.)", reply.text)
        assertEquals("Okay, I'll remind you in 1 minute: stand up.", reply.spoken)
    }

    @Test fun reminderFiresLater() {
        var heard: EngineReply? = null
        engine.asyncListener = { heard = it }
        say("remind me in 10 minutes to call Mom")
        timers.fire()
        assertEquals("Time's up! Reminder: call Mom.", heard?.text)
    }

    @Test fun reminderStatusAndCancel() {
        say("remind me in 10 minutes to call Mom")
        timers.remaining = 540
        assertEquals("About 9 minutes left until your reminder: call Mom.", text("how much time is left"))
        assertEquals("About 9 minutes left until your reminder: call Mom.", text("when is my reminder"))
        assertEquals("Reminder cancelled.", text("cancel the reminder"))
        assertFalse(timers.running)
        assertEquals("There's no timer running.", text("cancel the reminder"))
    }

    @Test fun onlyOneTimerOrReminderAtATime() {
        say("set a timer for 5 minutes")
        val reply = say("remind me in 10 minutes to call Mom")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertTrue(reply.text.startsWith("A timer or reminder is already running"))
        assertEquals(300L, timers.lastSeconds)
    }

    @Test fun timesOfDayAreRefusedHonestly() {
        listOf("remind me at 5 pm to call Mom", "remind me to buy milk", "remind me to buy milk tomorrow morning", "set a reminder").forEach {
            val reply = say(it)
            assertEquals(it, Outcome.FAILED, reply.outcome)
            assertEquals(it, CommandParser.REMINDER_HINT, reply.text)
        }
        assertFalse(timers.running)
    }

    @Test fun badReminderLengthsAreRefused() {
        assertEquals(Outcome.FAILED, say("remind me in 25 hours to sleep").outcome)
        assertEquals(Outcome.FAILED, say("remind me in 0 minutes to sleep").outcome)
        assertFalse(timers.running)
    }

    @Test fun reminderThatCannotStartIsNotReportedAsSet() {
        timers.failStart = true
        val reply = say("remind me in 5 minutes to stretch")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertFalse(reply.text.contains("remind you"))
    }

    @Test fun plainTimersStillWork() {
        assertEquals("Timer set for 5 minutes.", text("set a timer for 5 minutes"))
        assertEquals("Timer cancelled.", text("cancel the timer"))
    }

    // ---------------------------------------------------------------- editing notes

    private fun addNotes() = listOf("one", "two", "three").forEach { say("take a note $it") }

    @Test fun changesANote() {
        addNotes()
        val reply = say("change note 2 to Buy bread.")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertEquals("Changed note 2 from \"two\" to \"Buy bread\".", reply.text)
        assertEquals("Okay, note 2 now says: Buy bread.", reply.spoken)
        assertEquals(listOf("one", "Buy bread", "three"), notes.all().map { it.text })
    }

    @Test fun changesANoteByWordsAndOtherVerbs() {
        addNotes()
        say("replace note three with Hello World")
        say("update note number one to first: done")
        assertEquals(listOf("first: done", "two", "Hello World"), notes.all().map { it.text })
        assertEquals(3, notes.all().size)
    }

    @Test fun editNeverClaimsSuccessWhenItFailed() {
        addNotes()
        notes.failUpdate = true
        val reply = say("change note 1 to nope")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertEquals("one", notes.all()[0].text)
    }

    @Test fun editingANoteThatIsNotThere() {
        assertEquals("You have no notes.", text("change note 1 to x"))
        addNotes()
        assertEquals("You only have 3 notes.", text("change note 9 to x"))
        assertEquals("That note number isn't valid.", text("change note banana to x"))
        assertEquals(Outcome.FAILED, say("change note 1 to " + "x".repeat(CommandEngine.MAX_NOTE_LENGTH + 1)).outcome)
        assertEquals(listOf("one", "two", "three"), notes.all().map { it.text })
    }

    @Test fun lookalikesAreStillUnsupported() {
        listOf("change the channel", "change note", "remind", "reminders").forEach {
            assertEquals(it, Outcome.UNSUPPORTED, say(it).outcome)
        }
    }
}
