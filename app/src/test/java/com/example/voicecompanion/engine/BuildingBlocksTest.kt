package com.example.voicecompanion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberWordsTest {
    private fun convert(s: String) = NumberWords.replaceWords(s)

    @Test fun simpleNumbers() {
        assertEquals("5", convert("five"))
        assertEquals("15 minutes", convert("fifteen minutes"))
        assertEquals("0", convert("zero"))
    }

    @Test fun compoundNumbers() {
        assertEquals("25 times 4", convert("twenty five times four"))
        assertEquals("105", convert("one hundred and five"))
        assertEquals("2342", convert("two thousand three hundred forty two"))
        assertEquals("1000000", convert("one million"))
        assertEquals("100", convert("a hundred"))
    }

    @Test fun decimals() {
        assertEquals("3.5", convert("three point five"))
        assertEquals("3.5", convert("3 point 5"))
        assertEquals("0.25", convert("zero point two five"))
    }

    @Test fun separateNumbersStaySeparate() {
        assertEquals("1 2 3", convert("one two three"))
        assertEquals("25 and 3", convert("twenty five and three"))
    }

    @Test fun otherWordsAreUntouched() {
        assertEquals("what is the time", convert("what is the time"))
    }
}

class CalculatorTest {
    /** The formatted answer, the calculator's error message, or null if it is not a sum at all. */
    private fun calc(text: String): String? {
        val tokens = Calculator.tokenize(text) ?: return null
        return try {
            Calculator.format(Calculator.evaluate(tokens))
        } catch (e: CalcException) {
            e.message
        }
    }

    @Test fun basicArithmetic() {
        assertEquals("4", calc("2 + 2"))
        assertEquals("60", calc("12 times 5"))
        assertEquals("60", calc("twelve times five"))
        assertEquals("2.5", calc("10 divided by 4"))
        assertEquals("2.5", calc("10 over 4"))
        assertEquals("-3", calc("7 minus 10"))
        assertEquals("15", calc("5 x 3"))
        assertEquals("15", calc("5 \u00D7 3"))
        assertEquals("3", calc("9 \u00F7 3"))
        assertEquals("1002", calc("1,000 + 2"))
    }

    @Test fun precedenceBracketsAndPowers() {
        assertEquals("14", calc("2+3*4"))
        assertEquals("20", calc("(2+3)*4"))
        assertEquals("1024", calc("2 ^ 10"))
        assertEquals("256", calc("2 to the power of 8"))
        assertEquals("25", calc("5 squared"))
        assertEquals("27", calc("3 cubed"))
        assertEquals("-4", calc("-2^2"))
        assertEquals("512", calc("2^3^2"))
    }

    @Test fun percentOf() {
        assertEquals("30", calc("20 percent of 150"))
        assertEquals("12", calc("15% of 80"))
        assertEquals("0.2", calc("20 percent"))
    }

    @Test fun answersAreRoundedSensibly() {
        assertEquals("0.3", calc("0.1 + 0.2"))
        assertEquals("0.333333333333333", calc("1/3"))
        assertEquals("0", Calculator.format(-0.0))
        assertEquals("100", Calculator.format(100.0))
        assertEquals("123456789", Calculator.format(123456789.0))
        assertEquals("1E+20", Calculator.format(1e20))
    }

    @Test fun badSumsGiveClearMessages() {
        assertEquals("I can't divide by zero.", calc("1 / 0"))
        assertEquals("That sum doesn't look complete.", calc("5 +"))
        assertEquals("A bracket isn't closed.", calc("(2+3"))
        assertEquals("That sum doesn't look complete.", calc("2 + 3)"))
        assertEquals("I only understand percent as \"20 percent of 150\".", calc("50 + 10%"))
        assertEquals("That number is too big for me.", calc("10 ^ 1000"))
        assertEquals("That doesn't have a real answer.", calc("(-8) ^ 0.5"))
        assertEquals("I can't divide by zero.", calc("0 ^ -1"))
        assertEquals("That sum is too long for me.", calc("1+".repeat(60) + "1"))
    }

    @Test fun nonMathIsNotASum() {
        assertNull(Calculator.tokenize("hello"))
        assertNull(Calculator.tokenize("what is the time"))
        assertNull(Calculator.tokenize("5 and 3"))
        assertNull(Calculator.tokenize("drop table notes; 1+1"))
    }

    @Test fun sumsAreShownAndSpokenNaturally() {
        val percent = Calculator.render(Calculator.tokenize("20 percent of 150")!!)
        assertEquals("20% of 150", percent.display)
        assertEquals("20 percent of 150", percent.spoken)

        val plain = Calculator.render(Calculator.tokenize("5 + 3")!!)
        assertEquals("5 + 3", plain.display)
        assertEquals("5 plus 3", plain.spoken)

        val negative = Calculator.render(Calculator.tokenize("-5 + 3")!!)
        assertEquals("-5 + 3", negative.display)
        assertEquals("minus 5 plus 3", negative.spoken)
    }
}

class DurationParserTest {
    private fun secs(s: String) = DurationParser.parse(s)

    @Test fun commonLengths() {
        assertEquals(300L, secs("5 minutes"))
        assertEquals(300L, secs("5 min"))
        assertEquals(300L, secs("5min"))
        assertEquals(300L, secs("five minutes"))
        assertEquals(90L, secs("90 seconds"))
        assertEquals(10L, secs("10 secs"))
        assertEquals(10800L, secs("3 hrs"))
        assertEquals(9000L, secs("2.5 hours"))
    }

    @Test fun spokenForms() {
        assertEquals(3600L, secs("an hour"))
        assertEquals(60L, secs("a minute"))
        assertEquals(1800L, secs("half an hour"))
        assertEquals(30L, secs("half a minute"))
        assertEquals(5400L, secs("an hour and a half"))
        assertEquals(150L, secs("2 and a half minutes"))
        assertEquals(900L, secs("a quarter of an hour"))
        assertEquals(5400L, secs("1 hour 30 minutes"))
        assertEquals(5400L, secs("1 hour and 30 minutes"))
    }

    @Test fun noLengthMeansNull() {
        assertNull(secs("pasta"))
        assertNull(secs("5"))
        assertNull(secs("set a timer"))
    }

    @Test fun countsSeparateLengths() {
        assertEquals(1, DurationParser.extract("1 hour 30 minutes")!!.count)
        assertEquals(2, DurationParser.extract("5 minute timer for 10 minutes")!!.count)
    }

    @Test fun readableLengths() {
        assertEquals("1 second", DurationParser.humanize(1))
        assertEquals("5 minutes", DurationParser.humanize(300))
        assertEquals("1 minute and 30 seconds", DurationParser.humanize(90))
        assertEquals("1 hour", DurationParser.humanize(3600))
        assertEquals("1 hour, 1 minute and 1 second", DurationParser.humanize(3661))
    }
}

class NoteCodecTest {
    @Test fun roundTripKeepsEveryCharacter() {
        val notes = listOf(
            Note(1, "buy milk", 1000L),
            Note(2, "line one\nline two\ttabbed \\ backslash \\n not a newline", 2000L),
            Note(3, "\u0D15\u0D41\u0D31\u0D3F\u0D2A\u0D4D\u0D2A\u0D4D", 3000L),
        )
        assertEquals(notes, NoteCodec.decode(NoteCodec.encode(notes)))
    }

    @Test fun emptyStorageIsNoNotes() {
        assertTrue(NoteCodec.decode("").isEmpty())
        assertEquals("", NoteCodec.encode(emptyList()))
    }

    @Test fun damagedLinesAreSkippedNotFatal() {
        val stored = "1\t10\tgood\nnot a line\nx\t5\tbad id\n2\toops\tbad time\n3\t30\t\n4\t40\talso good"
        assertEquals(listOf(Note(1, "good", 10L), Note(4, "also good", 40L)), NoteCodec.decode(stored))
    }
}
