package com.example.voicecompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.voicecompanion.engine.CommandEngine
import com.example.voicecompanion.engine.EngineReply
import java.time.Clock
import java.util.Locale

private data class ChatMessage(val text: String, val fromUser: Boolean, val spoken: String? = null)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private lateinit var settings: PrefsSettings
    private lateinit var engine: CommandEngine
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = PrefsSettings(applicationContext)
        engine = CommandEngine(
            clock = Clock.systemDefaultZone(),
            notes = PrefsNoteStore(applicationContext),
            timers = AlarmTimerService(applicationContext) { askForNotifications() },
            settings = settings,
            apps = AndroidAppController(applicationContext),
            ui = AndroidUiController(applicationContext),
            ir = AndroidIrController(applicationContext),
        )
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.getDefault()
            }
        }
        setContent {
            MaterialTheme {
                CompanionScreen(
                    engine = engine,
                    voiceRepliesOn = { settings.voiceReplies },
                    // speak() only reports whether the engine accepted the text; false means text-only mode.
                    speak = { text ->
                        // The speed can be changed by voice command, so apply it before every utterance.
                        tts?.setSpeechRate(settings.speechRate)
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "companion_reply") == TextToSpeech.SUCCESS
                    },
                    stopSpeaking = { tts?.stop() },
                    voiceReport = { voiceCheck(this@MainActivity, tts, ttsReady) }
                )
            }
        }
    }

    // Android 13+ needs permission to show the timer-finished notification.
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        TimerEvents.appInForeground = true
    }

    override fun onStop() {
        TimerEvents.appInForeground = false
        super.onStop()
    }

    override fun onDestroy() {
        engine.shutdown()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

private fun speechErrorMessage(code: Int): String = when (code) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
        "I didn't catch that. Tap Talk and try again."
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
        "Microphone permission is missing. Allow it in Settings > Apps > Voice Companion."
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
        "The speech service could not reach the internet. Try Input: On-device, or type instead."
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
        "The speech service is busy. Wait a moment and try again."
    SpeechRecognizer.ERROR_AUDIO ->
        "Microphone problem. Check that no other app is using it."
    SpeechRecognizer.ERROR_CLIENT ->
        "Stopped. Tap Talk to try again."
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
        "Speech input isn't available for this language in this mode. Try the other input mode, or open Voice check."
    else -> "Speech recognition error. Try again or type a message."
}

@Composable
private fun CompanionScreen(
    engine: CommandEngine,
    voiceRepliesOn: () -> Boolean,
    speak: (String) -> Boolean,
    stopSpeaking: () -> Unit,
    voiceReport: () -> String
) {
    val context = LocalContext.current
    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                "Hello. I can tell the time and date, do simple maths, keep notes and run a timer, all without internet. Say or type \"help\" for examples. My AI brain is not connected yet.",
                false
            )
        )
    }
    var input by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready") }
    var speechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    val listState = rememberLazyListState()
    val languages = remember { testLanguages() }
    var languageIndex by remember { mutableStateOf(0) }
    val language = languages[languageIndex]
    val onDeviceAvailable = remember {
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
    var onDeviceMode by remember { mutableStateOf(false) }

    // Keep the newest message in view; otherwise replies fall off-screen after a few turns.
    LaunchedEffect(messages.size) { listState.animateScrollToItem(messages.lastIndex) }

    // Speaks a reply unless the user has muted voice replies, and returns the status line to show.
    fun speakReply(reply: EngineReply): String {
        if (!voiceRepliesOn()) {
            stopSpeaking()
            return "Ready. Voice replies are off (say \"unmute\" to turn them on)."
        }
        return if (speak(reply.spoken)) "Ready" else "Ready. Voice replies are unavailable, so replies are text only."
    }

    fun addUserMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        messages.add(ChatMessage(clean, true))
        input = ""
        val reply = engine.handle(clean)
        messages.add(ChatMessage(reply.text, false, reply.spoken))
        status = speakReply(reply)
    }

    // Things that happen later, such as a timer finishing, arrive here while the app is open.
    DisposableEffect(engine) {
        engine.asyncListener = { reply ->
            messages.add(ChatMessage(reply.text, false, reply.spoken))
            if (!listening) status = speakReply(reply)
        }
        onDispose { engine.asyncListener = null }
    }

    // The one place that opens the microphone, so every path behaves the same.
    fun startListening() {
        val recognizer = speechRecognizer ?: return
        stopSpeaking() // otherwise the microphone hears the assistant's own voice
        listening = true
        status = "Starting microphone…"
        val started = runCatching {
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    if (onDeviceMode) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            )
        }
        if (started.isFailure) {
            listening = false
            status = "Could not start listening (${started.exceptionOrNull()?.javaClass?.simpleName})."
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startListening()
        } else {
            status = "Microphone permission denied. Type instead, or allow it in Settings > Apps > Voice Companion."
        }
    }

    DisposableEffect(onDeviceMode) {
        val recognizer = runCatching {
            when {
                onDeviceMode && Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ->
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                SpeechRecognizer.isRecognitionAvailable(context) -> SpeechRecognizer.createSpeechRecognizer(context)
                else -> null
            }
        }.getOrNull()
        if (recognizer == null) {
            status = "Speech recognition is unavailable on this device. Open Voice check for details."
        } else {
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status = "Listening…" }
                override fun onBeginningOfSpeech() { status = "Listening…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { status = "Processing speech…" }
                override fun onError(error: Int) {
                    listening = false
                    status = "${speechErrorMessage(error)} (error $error)"
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val result = engine.pickBestTranscript(candidates)
                    if (result.isNullOrBlank()) {
                        status = "No speech detected. Tap Talk and try again."
                    } else {
                        addUserMessage(result)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            speechRecognizer = recognizer
        }
        onDispose {
            recognizer?.destroy()
            if (speechRecognizer === recognizer) speechRecognizer = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B1020)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column {
                Text("VOICE COMPANION", color = Color(0xFF91A7FF), fontWeight = FontWeight.Bold)
                Text("A voice-first AI project", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                Text(status, color = Color(0xFFABB6D3), style = MaterialTheme.typography.bodySmall)
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages) { message ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.88f)
                                .background(
                                    if (message.fromUser) Color(0xFF293A70) else Color(0xFF182238),
                                    RoundedCornerShape(18.dp)
                                )
                                .padding(14.dp)
                        ) {
                            // Selectable so the Voice check text can be copied out of the app.
                            SelectionContainer { Text(message.text, color = Color.White) }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Type a message…", color = Color(0xFF8792AD)) },
                singleLine = true
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { addUserMessage(input) },
                    modifier = Modifier.weight(1f),
                    enabled = input.isNotBlank()
                ) { Text("Send") }

                Button(
                    onClick = {
                        val recognizer = speechRecognizer
                        if (recognizer == null) {
                            status = "Speech recognition is unavailable. Open Voice check for details."
                        } else if (listening) {
                            recognizer.cancel()
                            listening = false
                            status = "Stopped"
                        } else if (ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            startListening()
                        } else {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (listening) "Stop" else "Talk")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = {
                        val last = messages.lastOrNull { !it.fromUser }
                        val lastReply = last?.spoken ?: last?.text
                        if (lastReply != null) speak(lastReply)
                    }
                ) { Text("Replay", color = Color(0xFF91A7FF)) }
                TextButton(
                    onClick = {
                        stopSpeaking()
                        status = "Ready"
                    }
                ) { Text("Stop voice", color = Color(0xFF91A7FF)) }
                TextButton(
                    onClick = {
                        val mode = if (onDeviceMode) "on-device" else "standard"
                        messages.add(ChatMessage(voiceReport() + "\nSpeech input: $mode, language $language", false))
                        onDeviceLanguageCheck(context) { messages.add(ChatMessage(it, false)) }
                    }
                ) { Text("Voice check", color = Color(0xFF91A7FF)) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    onClick = {
                        onDeviceMode = !onDeviceMode
                        status = if (onDeviceMode) "On-device speech input selected." else "Standard speech input selected."
                    },
                    modifier = Modifier.weight(1f),
                    enabled = onDeviceAvailable && !listening
                ) {
                    val label = when {
                        onDeviceMode -> "Input: On-device"
                        onDeviceAvailable -> "Input: Standard"
                        else -> "Input: Standard only"
                    }
                    Text(label, color = Color(0xFF91A7FF).copy(alpha = if (onDeviceAvailable && !listening) 1f else 0.4f))
                }
                TextButton(
                    onClick = { languageIndex = (languageIndex + 1) % languages.size },
                    modifier = Modifier.weight(1f),
                    enabled = !listening
                ) { Text("Language: $language", color = Color(0xFF91A7FF).copy(alpha = if (listening) 0.4f else 1f)) }
            }
        }
    }
}
