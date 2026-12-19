package com.example.voicecompanion.engine

import java.util.Locale

/**
 * Pluggable interface for a small language model.
 * Receives a compact prompt containing the user's request and current on-screen elements,
 * and returns one rigid action line (or null if unavailable/unsure).
 *
 * shortcut: synchronous contract for JVM tests; when wiring a slow on-device model in MainActivity,
 * call [CommandEngine.buildLmPrompt] on the main thread, run inference on a background thread,
 * and pass the raw output to [CommandEngine.executeLmOutput] back on the main thread.
 */
interface SmallLmResolver {
    val name: String
    fun resolve(prompt: String): String?
}

/** Structured action parsed from a small LM's single-line output. */
sealed class LmAction {
    data class OpenApp(val appName: String) : LmAction()
    data class ClickId(val id: Int) : LmAction()
    data class ClickLabel(val label: String) : LmAction()
    data class TypeText(val text: String, val target: String? = null) : LmAction()
    object ReadScreen : LmAction()
    object GoBack : LmAction()
    data class Scroll(val down: Boolean) : LmAction()
    data class Clarify(val question: String) : LmAction()
    object Unsupported : LmAction()
}

/**
 * Prompt builder and strict output parser for small-LM app control.
 * Expected model output (single line):
 *   OPEN <app name>
 *   CLICK <id>
 *   CLICK_LABEL <label>
 *   TYPE <text>
 *   TYPE_INTO <label> | <text>
 *   READ_SCREEN
 *   CLARIFY <short question>
 *   UNSUPPORTED
 */
object SmallLmProtocol {
    private const val MAX_ELEMENTS_IN_PROMPT = 25
    private const val MAX_ID = 500

    fun buildPrompt(utterance: String, screen: List<UiElement>): String {
        val sb = StringBuilder()
        sb.append("SCREEN:\n")
        if (screen.isEmpty()) {
            sb.append("none\n")
        } else {
            screen.take(MAX_ELEMENTS_IN_PROMPT).forEach { e ->
                val kind = if (e.editable) "input" else "btn"
                sb.append("[").append(e.id).append("] ").append(e.label).append(" (").append(kind).append(")\n")
            }
        }
        sb.append("USER: ").append(utterance.trim()).append("\n")
        sb.append("ACTION:")
        return sb.toString()
    }

    fun parseAction(rawOutput: String?): LmAction {
        if (rawOutput.isNullOrBlank()) return LmAction.Unsupported
        val firstLine = rawOutput
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            ?: return LmAction.Unsupported

        val cleaned = firstLine.removePrefix("ACTION:").trim()
        if (cleaned.isEmpty()) return LmAction.Unsupported

        val space = cleaned.indexOf(' ')
        val verb = (if (space < 0) cleaned else cleaned.substring(0, space)).uppercase(Locale.ROOT)
        val arg = if (space < 0) "" else cleaned.substring(space + 1).trim()

        return when (verb) {
            "OPEN" -> if (arg.isNotEmpty()) LmAction.OpenApp(arg) else LmAction.Unsupported
            "CLICK" -> {
                val id = arg.toIntOrNull()
                if (id != null && id in 1..MAX_ID) LmAction.ClickId(id) else LmAction.Unsupported
            }
            "CLICK_LABEL" -> if (arg.isNotEmpty()) LmAction.ClickLabel(arg) else LmAction.Unsupported
            "TYPE" -> if (arg.isNotEmpty()) LmAction.TypeText(unquote(arg), null) else LmAction.Unsupported
            "TYPE_INTO" -> {
                val pipe = arg.indexOf('|')
                if (pipe <= 0) return LmAction.Unsupported
                val target = arg.substring(0, pipe).trim()
                val text = unquote(arg.substring(pipe + 1).trim())
                if (target.isNotEmpty() && text.isNotEmpty()) {
                    LmAction.TypeText(text, target)
                } else {
                    LmAction.Unsupported
                }
            }
            "READ_SCREEN" -> LmAction.ReadScreen
            "BACK" -> LmAction.GoBack
            "SCROLL_DOWN" -> LmAction.Scroll(down = true)
            "SCROLL_UP" -> LmAction.Scroll(down = false)
            "CLARIFY" -> if (arg.isNotEmpty()) LmAction.Clarify(arg) else LmAction.Unsupported
            "UNSUPPORTED" -> LmAction.Unsupported
            else -> LmAction.Unsupported
        }
    }

    private fun unquote(value: String): String {
        val t = value.trim()
        return if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t.substring(1, t.length - 1)
        } else {
            t
        }
    }
}
