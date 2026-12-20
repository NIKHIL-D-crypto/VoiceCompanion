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

private class FakeUiController : UiController {
    override var isEnabled: Boolean = true
    var elements: List<UiElement> = emptyList()
    var settingsOpened = false
    val actions = mutableListOf<String>()

    override fun readScreen(): List<UiElement> = elements

    override fun clickByLabel(label: String): UiActionResult {
        if (!isEnabled) return UiActionResult.ServiceDisabled
        actions += "clickLabel:$label"
        return if (elements.any { it.label.equals(label, ignoreCase = true) }) {
            UiActionResult.Done("Tapped $label.")
        } else {
            UiActionResult.NotFound(label)
        }
    }

    override fun clickById(id: Int): UiActionResult {
        if (!isEnabled) return UiActionResult.ServiceDisabled
        actions += "clickId:$id"
        val found = elements.firstOrNull { it.id == id } ?: return UiActionResult.NotFound("item $id")
        return UiActionResult.Done("Tapped ${found.label}.")
    }

    override fun typeInto(target: String?, text: String): UiActionResult {
        if (!isEnabled) return UiActionResult.ServiceDisabled
        actions += "type:${target ?: "*"}:$text"
        val hasEditable = elements.any { it.editable }
        return if (hasEditable) {
            UiActionResult.Done("Typed \"$text\" into ${target ?: "Search"}.")
        } else {
            UiActionResult.NotFound(target ?: "text field")
        }
    }

    override fun goBack(): UiActionResult {
        if (!isEnabled) return UiActionResult.ServiceDisabled
        actions += "back"
        return UiActionResult.Done("Went back.")
    }

    override fun scroll(down: Boolean): UiActionResult {
        if (!isEnabled) return UiActionResult.ServiceDisabled
        actions += if (down) "scrollDown" else "scrollUp"
        return UiActionResult.Done(if (down) "Scrolled down." else "Scrolled up.")
    }

    override fun openSettings(): Boolean {
        settingsOpened = true
        return true
    }
}

class AppControlTest {
    private fun engineWith(
        launcher: AppLauncher? = null,
        ui: UiController? = null,
    ): CommandEngine = CommandEngine(
        clock = TestClock(),
        notes = FakeNoteStore(),
        timers = FakeTimerService(),
        settings = FakeSettings(),
        locale = Locale.US,
        apps = launcher,
        ui = ui,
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

    @Test fun notesContainingOpenOrTapStayNotes() {
        assertEquals(
            Parsed.Ok(Command.CreateNote("open the window")),
            CommandParser.parse("take a note open the window"),
        )
        assertEquals(
            Parsed.Ok(Command.CreateNote("tap play later")),
            CommandParser.parse("take a note tap play later"),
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
        val engine = engineWith(launcher = launcher)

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
        val reply = engineWith(launcher = null).handle("open calculator")
        assertEquals(Outcome.FAILED, reply.outcome)
    }

    @Test fun parsesScreenControlCommands() {
        assertEquals(Parsed.Ok(Command.ReadScreen), CommandParser.parse("read screen"))
        assertEquals(Parsed.Ok(Command.ReadScreen), CommandParser.parse("what's on screen?"))
        assertEquals(Parsed.Ok(Command.OpenControlSettings), CommandParser.parse("open accessibility settings"))
        assertEquals(Parsed.Ok(Command.OpenControlSettings), CommandParser.parse("enable app control"))
        assertEquals(Parsed.Ok(Command.TapTarget("Play", null)), CommandParser.parse("tap Play"))
        assertEquals(Parsed.Ok(Command.TapTarget("2", 2)), CommandParser.parse("tap 2"))
        assertEquals(Parsed.Ok(Command.TapTarget("two", 2)), CommandParser.parse("click item two"))
        assertEquals(Parsed.Ok(Command.TypeText("lo-fi", null)), CommandParser.parse("type lo-fi"))
        assertEquals(Parsed.Ok(Command.TypeText("lo-fi", "Search")), CommandParser.parse("type lo-fi into Search"))
        assertTrue(CommandParser.parse("tap") is Parsed.Invalid)
        assertTrue(CommandParser.parse("type") is Parsed.Invalid)
    }

    @Test fun readsScreenTapsAndTypesWhenEnabled() {
        val ui = FakeUiController().apply {
            elements = listOf(
                UiElement(1, "Search", editable = true, clickable = true),
                UiElement(2, "Play", editable = false, clickable = true),
            )
        }
        val engine = engineWith(ui = ui)

        val read = engine.handle("read screen")
        assertEquals(Outcome.SUCCESS, read.outcome)
        assertTrue(read.text.contains("1. Search (input)"))
        assertTrue(read.text.contains("2. Play"))

        val tapById = engine.handle("tap 2")
        assertEquals(Outcome.SUCCESS, tapById.outcome)
        assertEquals("Tapped Play.", tapById.text)

        val tapByLabel = engine.handle("tap Play")
        assertEquals(Outcome.SUCCESS, tapByLabel.outcome)

        val typed = engine.handle("type lo-fi into Search")
        assertEquals(Outcome.SUCCESS, typed.outcome)
        assertTrue(typed.text.contains("lo-fi"))

        assertEquals(listOf("clickId:2", "clickLabel:Play", "type:Search:lo-fi"), ui.actions)
    }

    @Test fun guidesUserWhenAccessibilityServiceIsOff() {
        val ui = FakeUiController().apply { isEnabled = false }
        val engine = engineWith(ui = ui)

        val read = engine.handle("read screen")
        assertEquals(Outcome.FAILED, read.outcome)
        assertTrue(read.text.contains("open accessibility settings"))

        val tap = engine.handle("tap Play")
        assertEquals(Outcome.FAILED, tap.outcome)

        val settings = engine.handle("open accessibility settings")
        assertEquals(Outcome.SUCCESS, settings.outcome)
        assertTrue(ui.settingsOpened)
    }

    @Test fun navigatesBackAndScrolls() {
        val ui = FakeUiController()
        val engine = engineWith(ui = ui)

        assertEquals(Outcome.SUCCESS, engine.handle("go back").outcome)
        assertEquals(Outcome.SUCCESS, engine.handle("scroll down").outcome)
        assertEquals(Outcome.SUCCESS, engine.handle("scroll up").outcome)
        assertEquals(listOf("back", "scrollDown", "scrollUp"), ui.actions)
    }

    @Test fun riskyTapRequiresConfirmationAndRespectsYesOrNo() {
        val ui = FakeUiController().apply {
            elements = listOf(
                UiElement(1, "Play", editable = false, clickable = true),
                UiElement(2, "Delete account", editable = false, clickable = true),
                UiElement(3, "Pay Now", editable = false, clickable = true),
            )
        }
        val engine = engineWith(ui = ui)

        // Safe label executes immediately
        assertEquals(Outcome.SUCCESS, engine.handle("tap Play").outcome)
        assertEquals(listOf("clickLabel:Play"), ui.actions)

        // Risky label by ID asks for confirmation, and "no" cancels without clicking
        val askDelete = engine.handle("tap 2")
        assertEquals(Outcome.NEEDS_CONFIRMATION, askDelete.outcome)
        assertTrue(askDelete.text.contains("Delete account"))
        assertEquals(listOf("clickLabel:Play"), ui.actions)

        val cancel = engine.handle("no")
        assertEquals(Outcome.SUCCESS, cancel.outcome)
        assertEquals(listOf("clickLabel:Play"), ui.actions)

        // Risky LM click asks for confirmation, and "yes" executes
        val askPay = engine.handle("lm exec CLICK 3")
        assertEquals(Outcome.NEEDS_CONFIRMATION, askPay.outcome)
        assertTrue(askPay.text.contains("Pay Now"))

        val confirm = engine.handle("yes")
        assertEquals(Outcome.SUCCESS, confirm.outcome)
        assertEquals(listOf("clickLabel:Play", "clickId:3"), ui.actions)
    }

    @Test fun picksFirstRecognizedSpeechHypothesis() {
        val engine = engineWith(ui = FakeUiController())
        assertEquals(
            "tap 2",
            engine.pickBestTranscript(listOf("tab 2", "tap 2", "top 2")),
        )
        assertEquals(
            "read screen",
            engine.pickBestTranscript(listOf("red screen", "read screen")),
        )
        assertEquals(
            "hello world",
            engine.pickBestTranscript(listOf("hello world", "something else")),
        )
    }

    @Test fun humanizesRemoteAppResourceIdsAndSkipsGenericContainers() {
        assertEquals("Power", humanizeViewId("com.ir.remote:id/btn_power"))
        assertEquals("Vol up", humanizeViewId("com.ir.remote:id/vol_up_btn"))
        assertEquals("Channel Down", humanizeViewId("com.ir.remote:id/icChannelDown"))
        assertEquals("Mute", humanizeViewId("com.ir.remote:id/mute"))
        assertEquals("Add", humanizeViewId("com.notes:id/fab_add"))
        assertEquals(null, humanizeViewId("com.ir.remote:id/container"))
        assertEquals(null, humanizeViewId("com.ir.remote:id/root_layout"))
        assertEquals(null, humanizeViewId(""))
        assertEquals(null, humanizeViewId(null))
    }
}
