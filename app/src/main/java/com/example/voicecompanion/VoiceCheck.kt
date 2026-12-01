package com.example.voicecompanion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Languages the speech tests can switch between: the phone's own, Malayalam, and US English. */
fun testLanguages(): List<String> = listOf(Locale.getDefault().toLanguageTag(), "ml-IN", "en-US").distinct()

/** Read-only snapshot of this phone's voice support, meant to be copied into a bug report. Changes nothing. */
fun voiceCheck(context: Context, tts: TextToSpeech?, ttsReady: Boolean): String {
    val locale = Locale.getDefault()
    val appVersion = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    val micGranted =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
    val network = when {
        capabilities == null -> "no active network"
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "internet reachable"
        else -> "connected, but no internet access"
    }

    val recognitionServices = context.packageManager
        .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        .joinToString { it.serviceInfo.packageName }
        .ifEmpty { "none visible" }
    // Not a public setting, so it may be unreadable on some phones; "unknown" is a valid answer.
    val defaultService = runCatching {
        Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
    }.getOrNull().orEmpty().ifEmpty { "unknown" }
    val onDevice = if (Build.VERSION.SDK_INT >= 33) {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context).yesNo()
    } else {
        "n/a (needs Android 13+)"
    }

    val speechOutput = if (tts == null || !ttsReady) {
        listOf("Speech output: NOT ready (no engine, or still starting)")
    } else {
        // Some TTS engines throw from voice queries, so a failure here must not break the report.
        runCatching {
            val voice = tts.voice
            val allVoices = tts.voices.orEmpty()
            val checked = listOf(locale, Locale.forLanguageTag("ml-IN")).distinctBy { it.toLanguageTag() }
            listOf(
                "Speech output engine: ${tts.defaultEngine}",
                "Current voice: ${voice?.name ?: "none"} (needs network: ${voice?.isNetworkConnectionRequired.yesNo()})",
            ) + checked.flatMap { l ->
                val sameLanguage = allVoices.filter { it.locale.language == l.language }
                listOf(
                    "Speech output ${l.toLanguageTag()}: ${ttsLanguage(tts, l)}",
                    "Offline voices for '${l.language}': ${sameLanguage.count { !it.isNetworkConnectionRequired }} of ${sameLanguage.size}",
                )
            }
        }.getOrElse { listOf("Speech output: could not read voice details (${it.javaClass.simpleName})") }
    }

    return (listOf(
        "Voice check - app $appVersion",
        "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "Language: ${locale.toLanguageTag()}",
        "Mic permission: ${if (micGranted) "granted" else "not granted"}",
        "Network: $network",
        "Recognition services: $recognitionServices",
        "Default recognition service: $defaultService",
        "Speech recognition available: ${SpeechRecognizer.isRecognitionAvailable(context).yesNo()}",
        "On-device recognition available: $onDevice",
    ) + speechOutput).joinToString("\n")
}

/**
 * Asks the phone's on-device speech service which languages it has, and reports through [onResult].
 * It always reports exactly once: an answer, an error, or a timeout after 8 seconds.
 */
fun onDeviceLanguageCheck(context: Context, onResult: (String) -> Unit) {
    if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
        onResult("On-device speech languages: not available (needs Android 13+ and an on-device speech service)")
        return
    }
    val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
    if (recognizer == null) {
        onResult("On-device speech languages: could not start the on-device speech service")
        return
    }
    val main = Handler(Looper.getMainLooper())
    var finished = false
    fun finish(text: String) {
        if (finished) return
        finished = true
        main.removeCallbacksAndMessages(null)
        recognizer.destroy()
        onResult(text)
    }
    main.postDelayed({ finish("On-device speech languages: no answer from the speech service after 8 seconds") }, 8000)

    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    runCatching {
        recognizer.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                val installed = recognitionSupport.installedOnDeviceLanguages
                val downloading = recognitionSupport.pendingOnDeviceLanguages
                val downloadable = recognitionSupport.supportedOnDeviceLanguages
                fun state(tag: String) = when {
                    installed.any { it.equals(tag, ignoreCase = true) } -> "installed"
                    downloading.any { it.equals(tag, ignoreCase = true) } -> "downloading"
                    downloadable.any { it.equals(tag, ignoreCase = true) } -> "downloadable"
                    else -> "not offered"
                }
                finish(
                    (listOf(
                        "On-device speech languages",
                        "Installed: ${installed.joinToString().ifEmpty { "none" }}",
                    ) + testLanguages().map { "$it: ${state(it)}" }).joinToString("\n")
                )
            }

            override fun onError(error: Int) {
                finish("On-device speech languages: the service could not report them (error $error)")
            }
        })
    }.onFailure { finish("On-device speech languages: check failed (${it.javaClass.simpleName})") }
}

private fun ttsLanguage(tts: TextToSpeech, locale: Locale): String = when (tts.isLanguageAvailable(locale)) {
    TextToSpeech.LANG_AVAILABLE,
    TextToSpeech.LANG_COUNTRY_AVAILABLE,
    TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "available"
    TextToSpeech.LANG_MISSING_DATA -> "voice data missing"
    else -> "not supported"
}

private fun Boolean?.yesNo(): String = when (this) {
    true -> "yes"
    false -> "no"
    null -> "unknown"
}
