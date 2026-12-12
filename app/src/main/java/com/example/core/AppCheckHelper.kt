package com.example.core

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

private const val HARNESS_META_PREFS = "appcheck_harness_meta"
private const val HAS_HARNESS_TOKEN_PREFIX = "has_harness_token_"

@Volatile
private var appCheckConfigured = false

fun configureAppCheck(context: Context, intent: Intent?) {
    if (appCheckConfigured) return
    val appCtx = context.applicationContext ?: context
    try {
        if (FirebaseApp.getApps(appCtx).isEmpty()) {
            FirebaseApp.initializeApp(appCtx)
        }

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val harnessMetaPrefs = appCtx.getSharedPreferences(HARNESS_META_PREFS, Context.MODE_PRIVATE)
        val harnessMetaKey = "$HAS_HARNESS_TOKEN_PREFIX$persistenceKey"

        val debugToken = if (BuildConfig.DEBUG) {
            intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.takeIf { it.isNotBlank() }
        } else {
            null
        }

        if (debugToken != null) {
            val prefs = appCtx.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            // Synchronous commit() ensures the debug token is persisted before provider init.
            prefs.edit()
                .putString(DEBUG_SECRET_KEY, debugToken)
                .commit()
            harnessMetaPrefs.edit()
                .putBoolean(harnessMetaKey, true)
                .commit()
            Log.d(TAG, "App Check debug secret configured successfully.")
        }

        val appCheck = FirebaseAppCheck.getInstance()
        val hasHarnessDebugToken = BuildConfig.DEBUG &&
            (debugToken != null || harnessMetaPrefs.getBoolean(harnessMetaKey, false))

        if (hasHarnessDebugToken) {
            appCheck.installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val resId = appCtx.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                appCtx.packageName
            )
            val siteKey = if (resId != 0) appCtx.getString(resId).trim() else ""
            if (siteKey.isNotBlank()) {
                appCheck.installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else if (BuildConfig.DEBUG) {
                Log.w(TAG, "No debug token or recaptcha_site_key found; falling back to DebugAppCheckProviderFactory.")
                appCheck.installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found or blank.")
            }
        }
        appCheck.setTokenAutoRefreshEnabled(true)
        appCheckConfigured = true
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

suspend fun forceRefreshAppCheckToken(): Boolean = withTimeoutOrNull(8_000L) {
    suspendCancellableCoroutine { cont ->
        runCatching {
            FirebaseAppCheck.getInstance()
                .getAppCheckToken(true)
                .addOnSuccessListener { token ->
                    val ok = token.token.isNotBlank()
                    if (cont.isActive) cont.resume(ok)
                }
                .addOnFailureListener { err ->
                    Log.w(TAG, "Force refresh App Check token failed: ${err.message}")
                    if (cont.isActive) cont.resume(false)
                }
        }.onFailure { err ->
            Log.w(TAG, "Force refresh App Check invocation failed: ${err.message}")
            if (cont.isActive) cont.resume(false)
        }
    }
} ?: false
