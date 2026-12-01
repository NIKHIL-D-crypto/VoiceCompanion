package com.example.voicecompanion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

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
            val language = when (tts.isLanguageAvailable(locale)) {
                TextToSpeech.LANG_AVAILABLE,
                TextToSpeech.LANG_COUNTRY_AVAILABLE,
                TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "available"
                TextToSpeech.LANG_MISSING_DATA -> "voice data missing"
                else -> "not supported"
            }
            val voice = tts.voice
            val sameLanguage = tts.voices.orEmpty().filter { it.locale.language == locale.language }
            listOf(
                "Speech output engine: ${tts.defaultEngine}",
                "Speech output language: $language",
                "Current voice: ${voice?.name ?: "none"} (needs network: ${voice?.isNetworkConnectionRequired.yesNo()})",
                "Offline voices for '${locale.language}': ${sameLanguage.count { !it.isNetworkConnectionRequired }} of ${sameLanguage.size}",
            )
        }.getOrElse { listOf("Speech output: could not read voice details (${it.javaClass.simpleName})") }
    }

    return (listOf(
        "Voice check - app $appVersion",
        "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "Language: ${locale.toLanguageTag()}",
        "Mic permission: ${if (micGranted) "granted" else "not granted"}",
        "Network: $network",
        "Recognition services: $recognitionServices",
        "Speech recognition available: ${SpeechRecognizer.isRecognitionAvailable(context).yesNo()}",
        "On-device recognition available: $onDevice",
    ) + speechOutput).joinToString("\n")
}

private fun Boolean?.yesNo(): String = when (this) {
    true -> "yes"
    false -> "no"
    null -> "unknown"
}
