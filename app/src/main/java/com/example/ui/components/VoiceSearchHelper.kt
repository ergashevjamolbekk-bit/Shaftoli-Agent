package com.example.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

@Composable
fun rememberVoiceSearchLauncher(
    promptText: String = "Gapiring — Shaftoli Agent eshitmoqda...",
    onResult: (String) -> Unit,
    onUnavailable: (String) -> Unit,
): () -> Unit {
    val latestOnResult by rememberUpdatedState(onResult)
    val latestOnUnavailable by rememberUpdatedState(onUnavailable)

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotBlank()) {
                latestOnResult(spoken)
            }
        }
    }

    return {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, promptText)
        }
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            latestOnUnavailable("Ushbu qurilmada ovozli qidiruv xizmati topilmadi.")
        } catch (e: Exception) {
            latestOnUnavailable(e.localizedMessage ?: "Ovozli qidiruvni ishga tushirib bo'lmadi.")
        }
    }
}
