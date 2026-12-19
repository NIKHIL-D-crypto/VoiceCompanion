package com.example.voicecompanion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private class FakeSmallLm(
    private val responder: (String) -> String?,
) : SmallLmResolver {
    override val name: String = "fake-slm"
    val prompts = mutableListOf<String>()

    override fun resolve(prompt: String): String? {
        prompts += prompt
        return responder(prompt)
    }
}

private class ScriptedUiController(
    override var isEnabled: Boolean = true,
    var elements: List<UiElement> = emptyList(),
) : UiController {
    val actions = mutableListOf<String>()

    override fun readScreen(): List<UiElement> = elements

    override fun clickByLabel(label: String): UiActionResult {
        actions += "clickLabel:$label"
        return UiActionResult.Done("Tapped $label.")
    }

    override fun clickById(id: Int): UiActionResult {
        actions += "clickId:$id"
        val label = elements.firstOrNull { it.id == id }?.label ?: "item $id"
        return UiActionResult.Done("Tapped $label.")
    }

    override fun typeInto(target: String?, text: String): UiActionResult {
        actions += "type:${target ?: "*"}:$text"
        return UiActionResult.Done("Typed \"$text\".")
    }

    override fun openSettings(): Boolean = true
}

class SmallLmTest {
    @Test fun buildsCompactPromptWithScreenElements() {
        val prompt = SmallLmProtocol.buildPrompt(
            utterance = "play music",
            screen = listOf(
                UiElement(1, "Search", editable = true, clickable = true),
                UiElement(2, "Play", editable = false, clickable = true),
            ),
        )
        assertTrue(prompt.contains("[1] Search (input)"))
        assertTrue(prompt.contains("[2] Play (btn)"))
        assertTrue(prompt.contains("USER: play music"))
        assertTrue(prompt.endsWith("ACTION:"))
    }

    @Test fun parsesValidActionsAndRejectsGarbage() {
        assertEquals(LmAction.OpenApp("Spotify"), SmallLmProtocol.parseAction("OPEN Spotify"))
        assertEquals(LmAction.ClickId(2), SmallLmProtocol.parseAction("CLICK 2"))
        assertEquals(LmAction.ClickLabel("Play"), SmallLmProtocol.parseAction("CLICK_LABEL Play"))
        assertEquals(LmAction.TypeText("lo-fi", null), SmallLmProtocol.parseAction("TYPE \"lo-fi\""))
        assertEquals(LmAction.TypeText("lo-fi", "Search"), SmallLmProtocol.parseAction("TYPE_INTO Search | lo-fi"))
        assertEquals(LmAction.ReadScreen, SmallLmProtocol.parseAction("READ_SCREEN"))
        assertEquals(LmAction.Clarify("Which song?"), SmallLmProtocol.parseAction("CLARIFY Which song?"))
        assertEquals(LmAction.Unsupported, SmallLmProtocol.parseAction("UNSUPPORTED"))
        assertEquals(LmAction.Unsupported, SmallLmProtocol.parseAction("CLICK 0"))
        assertEquals(LmAction.Unsupported, SmallLmProtocol.parseAction("CLICK 999"))
        assertEquals(LmAction.Unsupported, SmallLmProtocol.parseAction("random prose reply"))
        assertEquals(LmAction.ClickId(3), SmallLmProtocol.parseAction("```\nACTION: CLICK 3\n```"))
    }

    @Test fun regexCommandsBypassSmallLm() {
        val lm = FakeSmallLm { "OPEN Calculator" }
        val engine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            lm = lm,
        )
        val reply = engine.handle("what time is it")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertTrue(lm.prompts.isEmpty())
    }

    @Test fun fallsBackToSmallLmWithScreenContextAndExecutesAction() {
        val ui = ScriptedUiController(
            isEnabled = true,
            elements = listOf(
                UiElement(1, "Search", editable = true, clickable = true),
                UiElement(2, "Play", editable = false, clickable = true),
            ),
        )
        val lm = FakeSmallLm { "CLICK 2" }
        val engine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            ui = ui,
            lm = lm,
        )

        val reply = engine.handle("start playing the track")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertEquals("Tapped Play.", reply.text)
        assertEquals(1, lm.prompts.size)
        assertTrue(lm.prompts.single().contains("[2] Play (btn)"))
        assertEquals(listOf("clickId:2"), ui.actions)
    }

    @Test fun handlesClarifyAndLmExceptionsSafely() {
        val clarifyEngine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            lm = FakeSmallLm { "CLARIFY Which playlist should I play?" },
        )
        val clarify = clarifyEngine.handle("play something")
        assertEquals(Outcome.NEEDS_INFO, clarify.outcome)
        assertEquals("Which playlist should I play?", clarify.text)

        val crashingEngine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            lm = FakeSmallLm { throw IllegalStateException("model crash") },
        )
        val fallback = crashingEngine.handle("do something weird")
        assertEquals(Outcome.UNSUPPORTED, fallback.outcome)
        assertEquals(CommandEngine.UNSUPPORTED_TEXT, fallback.text)
    }

    @Test fun supportsSplitPromptAndExecuteForAsyncInference() {
        val ui = ScriptedUiController(
            isEnabled = true,
            elements = listOf(UiElement(1, "Search", editable = true, clickable = true)),
        )
        val engine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            ui = ui,
        )

        val prompt = engine.buildLmPrompt("search for jazz")
        assertTrue(prompt.contains("[1] Search (input)"))

        val reply = engine.executeLmOutput("TYPE_INTO Search | jazz")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertEquals(listOf("type:Search:jazz"), ui.actions)
    }
}
