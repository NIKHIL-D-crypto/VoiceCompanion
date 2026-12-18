package com.example.voicecompanion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private class FakeAppLauncher(
    private val handler: (String) -> AppLaunchResult,
) : AppLauncher {
    val queries = mutableListOf<String>()
    override fun open(appName: String): AppLaunchResult {
        queries += appName
        return handler(appName)
    }
}

class AppControlTest {
    private fun engineWith(launcher: AppLauncher?): CommandEngine = CommandEngine(
        clock = TestClock(),
        notes = FakeNoteStore(),
        timers = FakeTimerService(),
        settings = FakeSettings(),
        locale = Locale.US,
        apps = launcher,
    )

    @Test fun parsesOpenAndLaunchCommands() {
        assertEquals(Parsed.Ok(Command.OpenApp("calculator")), CommandParser.parse("open calculator"))
        assertEquals(Parsed.Ok(Command.OpenApp("WhatsApp")), CommandParser.parse("launch WhatsApp"))
        assertEquals(Parsed.Ok(Command.OpenApp("camera")), CommandParser.parse("please open the camera app"))
        assertEquals(Parsed.Ok(Command.OpenApp("Settings")), CommandParser.parse("Launch Settings."))
    }

    @Test fun bareOpenAsksWhichApp() {
        assertTrue(CommandParser.parse("open") is Parsed.Invalid)
        assertTrue(CommandParser.parse("launch") is Parsed.Invalid)
        assertTrue(CommandParser.parse("open the app") is Parsed.Invalid)
    }

    @Test fun notesContainingOpenStayNotes() {
        assertEquals(
            Parsed.Ok(Command.CreateNote("open the window")),
            CommandParser.parse("take a note open the window"),
        )
    }

    @Test fun opensMatchingAppAndReportsHonestly() {
        val launcher = FakeAppLauncher { name ->
            when (name.lowercase(Locale.ROOT)) {
                "calculator" -> AppLaunchResult.Opened("Calculator")
                "cam" -> AppLaunchResult.Ambiguous(listOf("Camera", "CamScanner"))
                "broken" -> AppLaunchResult.Failed("SecurityException")
                else -> AppLaunchResult.NotFound(name)
            }
        }
        val engine = engineWith(launcher)

        val opened = engine.handle("open calculator")
        assertEquals(Outcome.SUCCESS, opened.outcome)
        assertEquals("Opened Calculator.", opened.text)

        val missing = engine.handle("open nonexistent")
        assertEquals(Outcome.FAILED, missing.outcome)
        assertTrue(missing.text.contains("nonexistent"))

        val ambiguous = engine.handle("open cam")
        assertEquals(Outcome.FAILED, ambiguous.outcome)
        assertTrue(ambiguous.text.contains("Camera, CamScanner"))

        val failed = engine.handle("open broken")
        assertEquals(Outcome.FAILED, failed.outcome)
        assertTrue(failed.text.contains("SecurityException"))

        assertEquals(listOf("calculator", "nonexistent", "cam", "broken"), launcher.queries)
    }

    @Test fun reportsWhenAppLauncherIsNotConnected() {
        val reply = engineWith(null).handle("open calculator")
        assertEquals(Outcome.FAILED, reply.outcome)
    }
}
