package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

sealed interface WorkspaceAuthResult {
    data class Authorized(val accessToken: String) : WorkspaceAuthResult
    data class NeedsConsent(val intentSender: IntentSender) : WorkspaceAuthResult
    data class Error(val message: String) : WorkspaceAuthResult
}

object GoogleWorkspaceAuthManager {
    private const val TAG = "WorkspaceAuth"

    val WORKSPACE_SCOPES = listOf(
        Scope("https://www.googleapis.com/auth/gmail.readonly"),
        Scope("https://www.googleapis.com/auth/gmail.send"),
        Scope("https://www.googleapis.com/auth/drive"),
        Scope("https://www.googleapis.com/auth/calendar.readonly"),
        Scope("https://www.googleapis.com/auth/calendar.events"),
        Scope("https://www.googleapis.com/auth/contacts"),
    )

    suspend fun requestAuthorization(context: Context): WorkspaceAuthResult {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(WORKSPACE_SCOPES)
                .build()
            val result = Identity.getAuthorizationClient(context)
                .authorize(request)
                .await()
            val token = result.accessToken
            if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent
                if (pendingIntent != null) {
                    WorkspaceAuthResult.NeedsConsent(pendingIntent.intentSender)
                } else {
                    WorkspaceAuthResult.Error("Ruxsat oynasini ochib bo'lmadi.")
                }
            } else if (!token.isNullOrBlank()) {
                WorkspaceAuthResult.Authorized(token)
            } else {
                WorkspaceAuthResult.Error("Google Workspace tokeni olinmadi.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Workspace authorization failed", e)
            WorkspaceAuthResult.Error(e.localizedMessage ?: "Google Workspace ruxsatida xatolik yuz berdi.")
        }
    }

    fun extractTokenFromIntent(context: Context, data: Intent?): Result<String> {
        return try {
            val authResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
            if (!token.isNullOrBlank()) {
                Result.success(token)
            } else {
                Result.failure(IllegalStateException("Ruxsat tokeni bo'sh qaytdi."))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse authorization intent result", e)
            Result.failure(e)
        }
    }
}
