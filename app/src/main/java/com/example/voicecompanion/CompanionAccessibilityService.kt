package com.example.voicecompanion

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.voicecompanion.engine.UiActionResult
import com.example.voicecompanion.engine.UiController
import com.example.voicecompanion.engine.UiElement

/**
 * Reads interactive elements on the active screen and performs click/type actions when enabled
 * by the user in Android Accessibility settings.
 * shortcut: stateless re-walk per command (no gesture/scroll support yet), upgrade in Step 3 if needed.
 */
class CompanionAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is read on demand when a command runs.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun readElements(): List<UiElement> = collectInteractiveNodes().map { it.first }

    fun clickById(id: Int): UiActionResult {
        val match = collectInteractiveNodes().firstOrNull { it.first.id == id }
            ?: return UiActionResult.NotFound("item $id")
        return if (clickNode(match.second)) {
            UiActionResult.Done("Tapped ${match.first.label}.")
        } else {
            UiActionResult.Failed("the app ignored the tap")
        }
    }

    fun clickByLabel(label: String): UiActionResult {
        val query = label.trim()
        if (query.isEmpty()) return UiActionResult.NotFound(label)
        val items = collectInteractiveNodes()
        val match = items.firstOrNull { it.first.label.equals(query, ignoreCase = true) }
            ?: items.firstOrNull { it.first.label.contains(query, ignoreCase = true) }
            ?: return UiActionResult.NotFound(query)
        return if (clickNode(match.second)) {
            UiActionResult.Done("Tapped ${match.first.label}.")
        } else {
            UiActionResult.Failed("the app ignored the tap")
        }
    }

    fun typeInto(target: String?, text: String): UiActionResult {
        val editable = collectInteractiveNodes().filter { it.first.editable }
        val match = if (target.isNullOrBlank()) {
            editable.firstOrNull { it.second.isFocused } ?: editable.firstOrNull()
        } else {
            val query = target.trim()
            editable.firstOrNull { it.first.label.equals(query, ignoreCase = true) }
                ?: editable.firstOrNull { it.first.label.contains(query, ignoreCase = true) }
        } ?: return UiActionResult.NotFound(target?.trim()?.ifEmpty { null } ?: "text field")

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (match.second.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            UiActionResult.Done("Typed \"$text\" into ${match.first.label}.")
        } else {
            UiActionResult.Failed("the app rejected text input")
        }
    }

    fun goBack(): UiActionResult =
        if (performGlobalAction(GLOBAL_ACTION_BACK)) {
            UiActionResult.Done("Went back.")
        } else {
            UiActionResult.Failed("the system ignored back")
        }

    fun scroll(down: Boolean): UiActionResult {
        val root = activeRoot() ?: return UiActionResult.NotFound("scrollable area")
        val target = findScrollable(root, 0) ?: return UiActionResult.NotFound("scrollable area")
        val action = if (down) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return if (target.performAction(action)) {
            UiActionResult.Done(if (down) "Scrolled down." else "Scrolled up.")
        } else {
            UiActionResult.Failed("already at the edge or cannot scroll")
        }
    }

    private fun findScrollable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > MAX_DEPTH) return null
        if (node.isVisibleToUser && node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollable(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun activeRoot(): AccessibilityNodeInfo? {
        // In split-screen, prefer the other visible app window over Voice Companion itself.
        val otherRoot = windows
            ?.firstOrNull { win ->
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    win.root?.packageName?.toString() != packageName
            }
            ?.root
        return otherRoot ?: rootInActiveWindow
    }

    private fun collectInteractiveNodes(): List<Pair<UiElement, AccessibilityNodeInfo>> {
        val root = activeRoot() ?: return emptyList()
        val result = mutableListOf<Pair<UiElement, AccessibilityNodeInfo>>()
        walk(root, 0, result)
        return result
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<Pair<UiElement, AccessibilityNodeInfo>>,
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_ELEMENTS) return
        if (node.isVisibleToUser && (node.isClickable || node.isEditable)) {
            val label = extractLabel(node)
                ?: if (node.isEditable) "Text field" else null
            if (label != null) {
                val element = UiElement(
                    id = out.size + 1,
                    label = label.take(MAX_LABEL_LENGTH),
                    editable = node.isEditable,
                    clickable = node.isClickable,
                )
                out += element to node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walk(child, depth + 1, out)
            if (out.size >= MAX_ELEMENTS) return
        }
    }

    private fun extractLabel(node: AccessibilityNodeInfo): String? {
        val direct = node.text?.toString()?.trim()?.ifEmpty { null }
            ?: node.contentDescription?.toString()?.trim()?.ifEmpty { null }
        if (direct != null) return direct
        // Common in Compose/ViewGroups where a clickable container wraps a TextView.
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childText = child.text?.toString()?.trim()?.ifEmpty { null }
                ?: child.contentDescription?.toString()?.trim()?.ifEmpty { null }
            if (childText != null) return childText
        }
        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        repeat(4) {
            val n = current ?: return false
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            current = n.parent
        }
        return false
    }

    companion object {
        private const val MAX_ELEMENTS = 40
        private const val MAX_DEPTH = 30
        private const val MAX_LABEL_LENGTH = 80

        @Volatile
        var instance: CompanionAccessibilityService? = null
            private set
    }
}

/** Connects [CommandEngine] to [CompanionAccessibilityService] without leaking Android types into engine/. */
class AndroidUiController(private val context: Context) : UiController {
    override val isEnabled: Boolean
        get() = CompanionAccessibilityService.instance != null

    override fun readScreen(): List<UiElement> =
        CompanionAccessibilityService.instance?.readElements().orEmpty()

    override fun clickByLabel(label: String): UiActionResult =
        CompanionAccessibilityService.instance?.clickByLabel(label) ?: UiActionResult.ServiceDisabled

    override fun clickById(id: Int): UiActionResult =
        CompanionAccessibilityService.instance?.clickById(id) ?: UiActionResult.ServiceDisabled

    override fun typeInto(target: String?, text: String): UiActionResult =
        CompanionAccessibilityService.instance?.typeInto(target, text) ?: UiActionResult.ServiceDisabled

    override fun goBack(): UiActionResult =
        CompanionAccessibilityService.instance?.goBack() ?: UiActionResult.ServiceDisabled

    override fun scroll(down: Boolean): UiActionResult =
        CompanionAccessibilityService.instance?.scroll(down) ?: UiActionResult.ServiceDisabled

    override fun openSettings(): Boolean = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}
