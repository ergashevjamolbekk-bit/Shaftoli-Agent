package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.core.TelegramBotController

class TelegramBotBootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_RESTART_BOT = "com.example.action.RESTART_TELEGRAM_BOT"
        private const val TAG = "TelegramBotBootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == ACTION_RESTART_BOT
        ) {
            Log.d(TAG, "Received $action; checking persistent Telegram bot state")
            TelegramBotController.autoStartIfEnabled(context.applicationContext)
        }
    }
}
