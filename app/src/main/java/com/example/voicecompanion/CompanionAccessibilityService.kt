package com.example.voicecompanion

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.voicecompanion.engine.CommandEngine
import com.example.voicecompanion.engine.Outcome
import com.example.voicecompanion.engine.UiActionResult
import com.example.voicecompanion.engine.UiController
import com.example.voicecompanion.engine.UiElement
import com.example.voicecompanion.engine.humanizeViewId
import java.time.Clock
import java.util.Locale
import kotlin.math.abs

/**
 * Reads interactive elements on the active screen, performs click/type/navigation actions,
 * and shows a floating Talk button via TYPE_ACCESSIBILITY_OVERLAY for full-screen app control.
 */
class CompanionAccessibilityService : AccessibilityService() {
    private var windowManager: WindowManager? = null
    private var talkButton: TextView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var overlaySettings: PrefsSettings? = null
    private var overlayEngine: CommandEngine? = null
    private var listening = false

    override fun onServiceConnected() {
        instance = this
        val settings = PrefsSettings(applicationContext)
        overlaySettings = settings
        overlayEngine = CommandEngine(
            clock = Clock.systemDefaultZone(),
            notes = PrefsNoteStore(applicationContext),
            timers = AlarmTimerService(applicationContext) {},
            settings = settings,
            apps = AndroidAppController(applicationContext),
            ui = AndroidUiController(applicationContext),
            ir = AndroidIrController(applicationContext),
        )
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.getDefault()
        }
        attachOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is read on demand when a command runs.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupOverlay()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupOverlay()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- floating Talk overlay

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun attachOverlay() {
        if (talkButton != null) return
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val sizePx = dp(56)
        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - sizePx - dp(12)).coerceAtLeast(0)
            y = (dm.heightPixels / 2 - sizePx / 2).coerceAtLeast(0)
        }

        val button = TextView(this).apply {
            text = "Talk"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = pillDrawable(Color.parseColor("#293A70"))
            elevation = dp(6).toFloat()
            contentDescription = "Voice Companion Talk"
            setOnClickListener { toggleListening() }
        }

        val dragSlop = dp(8)
        var startX = 0
        var startY = 0
        var startRawX = 0f
        var startRawY = 0f
        var dragging = false
        var longPressed = false
        val hideRunnable = Runnable {
            if (!dragging) {
                longPressed = true
                removeOverlay()
                toast("Floating Talk hidden. Toggle App Control off/on to restore.")
            }
        }

        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    startRawX = event.rawX
                    startRawY = event.rawY
                    dragging = false
                    longPressed = false
                    v.removeCallbacks(hideRunnable)
                    v.postDelayed(hideRunnable, 650L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (!dragging && (abs(dx) > dragSlop || abs(dy) > dragSlop)) {
                        dragging = true
                        v.removeCallbacks(hideRunnable)
                    }
                    if (dragging) {
                        val maxX = (resources.displayMetrics.widthPixels - sizePx).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - sizePx).coerceAtLeast(0)
                        params.x = (startX + dx).coerceIn(0, maxX)
                        params.y = (startY + dy).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(hideRunnable)
                    if (!dragging && !longPressed) v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(hideRunnable)
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(button, params)
            talkButton = button
        }
    }

    private fun pillDrawable(fillColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        setStroke(dp(2), Color.parseColor("#91A7FF"))
    }

    private fun setListeningUi(active: Boolean) {
        listening = active
        talkButton?.apply {
            text = if (active) "Stop" else "Talk"
            background = pillDrawable(Color.parseColor(if (active) "#B3261E" else "#293A70"))
        }
    }

    private fun toggleListening() {
        if (listening) {
            speechRecognizer?.cancel()
            setListeningUi(false)
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            toast("Open Voice Companion and tap Talk once to allow microphone.")
            return
        }
        val recognizer = ensureRecognizer()
        if (recognizer == null) {
            toast("Speech recognition is unavailable on this device.")
            return
        }
        tts?.stop()
        setListeningUi(true)
        val started = runCatching {
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                },
            )
        }
        if (started.isFailure) {
            setListeningUi(false)
            toast("Could not start microphone.")
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        speechRecognizer?.let { return it }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull() ?: return null
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                setListeningUi(false)
                toast("Didn't catch that (error $error).")
            }
            override fun onResults(results: Bundle?) {
                setListeningUi(false)
                val engine = overlayEngine ?: return
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val spoken = engine.pickBestTranscript(candidates)
                if (spoken.isNullOrBlank()) {
                    toast("No speech detected.")
                    return
                }
                val reply = engine.handle(spoken)
                val toastText = if (reply.outcome == Outcome.SUCCESS) {
                    reply.text
                } else {
                    "Heard \"$spoken\": ${reply.text}"
                }
                toast(toastText)
                val settings = overlaySettings
                if (ttsReady && settings?.voiceReplies != false) {
                    if (settings != null) tts?.setSpeechRate(settings.speechRate)
                    tts?.speak(reply.spoken, TextToSpeech.QUEUE_FLUSH, null, "overlay_reply")
                }
            }
        })
        speechRecognizer = recognizer
        return recognizer
    }

    private fun removeOverlay() {
        val view = talkButton ?: return
        talkButton = null
        runCatching { windowManager?.removeView(view) }
    }

    private fun cleanupOverlay() {
        setListeningUi(false)
        removeOverlay()
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ttsReady = false
        overlayEngine?.shutdown()
        overlayEngine = null
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- UI actions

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
        // Prefer another visible app window over Voice Companion itself.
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
        // Fallback for icon-only buttons (common in TV/AC remote apps): read viewIdResourceName.
        humanizeViewId(node.viewIdResourceName)?.let { return it }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            humanizeViewId(child.viewIdResourceName)?.let { return it }
        }
        // Last resort for completely unlabeled clickable ImageButton/ImageView icons.
        val cls = node.className?.toString().orEmpty()
        if (node.isClickable && (cls.contains("ImageButton") || cls.contains("ImageView") || cls.endsWith("Button"))) {
            return "Icon button"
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
