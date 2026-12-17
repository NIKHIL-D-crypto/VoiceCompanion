package com.example.voicecompanion.engine

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MoreCommandsTest {
    private lateinit var clock: TestClock
    private lateinit var notes: FakeNoteStore
    private lateinit var engine: CommandEngine

    @Before fun setUp() {
        clock = TestClock() // Tuesday 15 December 2026
        notes = FakeNoteStore()
        engine = CommandEngine(clock, notes, FakeTimerService(), FakeSettings(), Locale.US, Random(7))
    }

    private fun say(text: String) = engine.handle(text)
    private fun text(s: String) = say(s).text
    private fun addNotes() = listOf("one", "two", "three").forEach { say("take a note $it") }

    // ---------------------------------------------------------------- single notes

    @Test fun readsAndCountsNotes() {
        assertEquals("You have no notes.", text("how many notes do i have"))
        assertEquals(Outcome.FAILED, say("read note 1").outcome)
        addNotes()
        assertEquals("You have 3 notes.", text("how many notes do i have"))
        assertEquals("Note 2: \"two\"", text("read note 2"))
        assertEquals("Note 2 says: two", say("read note 2").spoken)
        assertEquals("Note 3: \"three\"", text("what does note three say"))
        assertEquals("You only have 3 notes.", text("read note 9"))
    }

    @Test fun deletesOneNoteAfterConfirmation() {
        addNotes()
        val ask = say("delete note 2")
        assertEquals(Outcome.NEEDS_CONFIRMATION, ask.outcome)
        assertEquals("Delete note 2: \"two\"? Say yes to confirm or no to keep it.", ask.text)
        assertEquals(3, notes.all().size)
        assertEquals("Deleted note 2.", text("yes"))
        assertEquals(listOf("one", "three"), notes.all().map { it.text })
    }

    @Test fun deletesTheLastNote() {
        addNotes()
        say("delete my last note")
        say("yes")
        assertEquals(listOf("one", "two"), notes.all().map { it.text })
    }

    @Test fun decliningOrWaitingTooLongKeepsTheNote() {
        addNotes()
        say("delete note 1")
        assertEquals(Outcome.NEEDS_CONFIRMATION, say("maybe").outcome)
        assertEquals("Okay, I kept the note.", text("no"))
        say("delete note 1")
        clock.advanceSeconds(61)
        assertEquals(Outcome.UNSUPPORTED, say("yes").outcome)
        assertEquals(3, notes.all().size)
    }

    @Test fun failedDeleteIsNotReportedAsDone() {
        addNotes()
        say("delete note 3")
        notes.failRemove = true
        val reply = say("yes")
        assertEquals(Outcome.FAILED, reply.outcome)
        assertEquals(3, notes.all().size)
    }

    @Test fun deletingFromNowhereIsHonest() {
        assertEquals("You have no notes to delete.", text("delete note 1"))
        addNotes()
        assertEquals("You only have 3 notes.", text("delete note 7"))
        assertTrue(notes.all().size == 3)
    }

    // ---------------------------------------------------------------- conversions

    @Test fun convertsUnits() {
        assertEquals("5 kilometers = 3.10686 miles", text("convert 5 km to miles"))
        assertEquals("5 kilometers is 3.10686 miles", say("convert 5 km to miles").spoken)
        assertEquals("5 kilometers = 3.10686 miles", text("5 km in miles"))
        assertEquals("3 inches = 7.62 centimeters", text("how many cm in 3 inches"))
        assertEquals("1 mile = 1.60934 kilometers", text("convert a mile to km"))
        assertEquals("10 pounds = 4.53592 kilograms", text("convert 10 pounds to kilograms"))
        assertEquals("2 US cups = 473.176 milliliters", text("convert 2 cups to milliliters"))
        assertEquals("3 US teaspoons = 1 US tablespoon", text("convert 3 teaspoons to tablespoons"))
    }

    @Test fun convertsTemperatures() {
        assertEquals("100 degrees Fahrenheit = 37.7778 degrees Celsius", text("convert 100 fahrenheit to celsius"))
        assertEquals("70 degrees Fahrenheit = 21.1111 degrees Celsius", text("what is 70 degrees fahrenheit in celsius"))
        assertEquals("0 degrees Celsius = 273.15 kelvin", text("convert 0 celsius to kelvin"))
        assertEquals("-40 degrees Celsius = -40 degrees Fahrenheit", text("convert -40 celsius to fahrenheit"))
        assertEquals("-10 degrees Celsius = 14 degrees Fahrenheit", text("convert minus 10 celsius to fahrenheit"))
        assertEquals("That's below absolute zero.", text("convert -300 celsius to kelvin"))
    }

    @Test fun badConversionsExplainThemselves() {
        assertEquals("I can't convert length to weight.", text("convert 5 km to kg"))
        assertEquals(CommandParser.CONVERT_HINT, text("convert 5 zorgs to miles"))
        assertEquals(Outcome.FAILED, say("convert 5 zorgs to miles").outcome)
    }

    // ---------------------------------------------------------------- dates

    @Test fun relativeDates() {
        assertEquals("Tomorrow is Wednesday, December 16, 2026.", text("what day is tomorrow"))
        assertEquals("Tomorrow is Wednesday, December 16, 2026.", text("what is tomorrow's date"))
        assertEquals("Yesterday was Monday, December 14, 2026.", text("what was the date yesterday"))
        assertEquals("In 10 days it will be Friday, December 25, 2026.", text("what day will it be in 10 days"))
        assertEquals("In 2 weeks it will be Tuesday, December 29, 2026.", text("what is the date in 2 weeks"))
        assertEquals("In 1 week it will be Tuesday, December 22, 2026.", text("what day will it be in a week"))
        assertEquals("3 days ago it was Saturday, December 12, 2026.", text("what was the date 3 days ago"))
        assertEquals("In 3 months it will be Monday, March 15, 2027.", text("what is the date three months from now"))
    }

    @Test fun daysUntil() {
        assertEquals("There are 10 days until Friday, December 25, 2026.", text("how many days until december 25"))
        assertEquals("There are 10 days until Friday, December 25, 2026.", text("how many days until christmas"))
        assertEquals("There are 10 days until Friday, December 25, 2026.", text("how many days until the 25th of december"))
        assertEquals("That's today.", text("how many days until december 15"))
        assertEquals("There is 1 day until Wednesday, December 16, 2026.", text("how many days until december 16"))
        assertEquals("There are 17 days until Friday, January 1, 2027.", text("how many days until new year's day"))
        assertTrue(text("how many days until february 29").contains("February 29, 2028"))
        val past = text("how many days until december 25, 2020")
        assertTrue(past, past.contains("was") && past.contains("days ago"))
    }

    @Test fun impossibleDatesAreRefused() {
        assertEquals("That date doesn't exist.", text("how many days until february 30"))
        assertEquals(Outcome.FAILED, say("how many days until february 30").outcome)
        assertEquals("That's too far away for me.", text("what day will it be in 999999999 days"))
    }

    // ---------------------------------------------------------------- chance

    @Test fun flipsCoins() {
        val results = (1..200).map { text("flip a coin") }.toSet()
        assertEquals(setOf("Heads.", "Tails."), results)
    }

    @Test fun rollsDiceWithinTheirSides() {
        val d6 = (1..300).map { text("roll a die").removePrefix("You rolled a ").removeSuffix(".").toInt() }
        assertEquals((1..6).toSet(), d6.toSet())
        val d20 = (1..300).map { text("roll a 20 sided die").removePrefix("You rolled a ").removeSuffix(".").toInt() }
        assertTrue(d20.all { it in 1..20 } && d20.max() > 6)
        assertTrue(text("roll a d12").startsWith("You rolled a "))
        assertEquals("A die needs between 2 and 1000 sides.", text("roll a 1 sided die"))
        assertEquals("A die needs between 2 and 1000 sides.", text("roll a die with 5000 sides"))
    }

    @Test fun picksNumbersInARange() {
        val picks = (1..200).map { text("pick a number between 5 and 10").removePrefix("Your number is ").removeSuffix(".").toInt() }
        assertEquals((5..10).toSet(), picks.toSet())
        assertEquals("Your number is 3.", text("pick a number between 3 and 3"))
        assertTrue(text("give me a random number from -5 to 5").startsWith("Your number is "))
        assertEquals("The first number should be the smaller one.", text("pick a number between 10 and 5"))
        assertEquals(Outcome.FAILED, say("random number between 1 and 99999999999").outcome)
    }

    @Test fun lookalikesAreStillUnsupported() {
        listOf("flip the table", "how many days until my birthday", "roll the dice game", "convert", "delete note").forEach {
            assertEquals(it, Outcome.UNSUPPORTED, say(it).outcome)
        }
        assertFalse(notes.all().isNotEmpty())
    }
}
