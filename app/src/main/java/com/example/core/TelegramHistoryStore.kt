package com.example.core

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Atomic disk-persisted per-chat conversation history (modeled after bot.py HistoryStore).
 * Ensures every chat retains up to [maxMessages] turns across app closes and restarts,
 * and always begins with a "user" message.
 */
class TelegramHistoryStore(
    context: Context,
    private val maxMessages: Int = 20,
) {
    companion object {
        private const val TAG = "TelegramHistoryStore"
        private const val FILE_NAME = "telegram_history.json"
    }

    private val historyFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val data = ConcurrentHashMap<String, MutableList<Pair<String, String>>>()
    private val ioLock = Any()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        synchronized(ioLock) {
            if (!historyFile.exists()) return
            runCatching {
                val raw = historyFile.readText(Charsets.UTF_8)
                if (raw.isBlank()) return
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val chatKey = keys.next()
                    val arr = root.optJSONArray(chatKey) ?: continue
                    val list = mutableListOf<Pair<String, String>>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val role = obj.optString("role", "user").let {
                            if (it == "model" || it == "assistant") "model" else "user"
                        }
                        val content = obj.optString("content", "")
                        if (content.isNotBlank()) {
                            list.add(role to content)
                        }
                    }
                    trimToRulesLocked(list)
                    if (list.isNotEmpty()) {
                        data[chatKey] = list
                    }
                }
                Log.d(TAG, "Loaded Telegram chat history for ${data.size} chats")
            }.onFailure { err ->
                Log.w(TAG, "Could not parse history file; starting clean: ${err.message}")
            }
        }
    }

    private fun trimToRulesLocked(list: MutableList<Pair<String, String>>) {
        while (list.size > maxMessages || (list.isNotEmpty() && list.first().first != "user")) {
            list.removeAt(0)
        }
    }

    private fun saveToDiskLocked() {
        runCatching {
            historyFile.parentFile?.mkdirs()
            val root = JSONObject()
            for ((chatKey, messages) in data.entries) {
                val arr = JSONArray()
                for ((role, content) in messages) {
                    arr.put(
                        JSONObject().apply {
                            put("role", role)
                            put("content", content)
                        }
                    )
                }
                root.put(chatKey, arr)
            }
            val tmpFile = File(historyFile.parentFile, "$FILE_NAME.tmp")
            tmpFile.writeText(root.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(historyFile)) {
                historyFile.writeText(root.toString(), Charsets.UTF_8)
                tmpFile.delete()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed saving Telegram history: ${err.message}")
        }
    }

    fun getHistory(chatKey: String): List<Pair<String, String>> {
        synchronized(ioLock) {
            return data[chatKey]?.toList() ?: emptyList()
        }
    }

    fun appendTurn(chatKey: String, userText: String, modelReply: String) {
        synchronized(ioLock) {
            val list = data.getOrPut(chatKey) { mutableListOf() }
            list.add("user" to userText)
            list.add("model" to modelReply)
            trimToRulesLocked(list)
            saveToDiskLocked()
        }
    }

    fun clearChat(chatKey: String) {
        synchronized(ioLock) {
            data.remove(chatKey)
            saveToDiskLocked()
        }
    }

    fun clearAll() {
        synchronized(ioLock) {
            data.clear()
            saveToDiskLocked()
        }
    }
}
