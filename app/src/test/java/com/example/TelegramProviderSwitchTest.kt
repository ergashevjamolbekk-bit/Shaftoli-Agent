package com.example

import com.example.core.TelegramBotController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramProviderSwitchTest {

    @Test
    fun `inferProviderForKey and compatibility helpers isolate Groq and Gemini credentials`() {
        assertEquals("groq", TelegramBotController.inferProviderForKey("gsk_test_1234567890"))
        assertEquals("gemini_api", TelegramBotController.inferProviderForKey("AIzaSyTest1234567890"))
        assertEquals("openrouter", TelegramBotController.inferProviderForKey("sk-or-v1-test1234"))
        assertEquals("openai", TelegramBotController.inferProviderForKey("sk-proj-test1234"))

        assertFalse(TelegramBotController.isKeyCompatibleWithProvider("gsk_test_1234567890", "gemini_api"))
        assertTrue(TelegramBotController.isKeyCompatibleWithProvider("gsk_test_1234567890", "groq"))
        assertTrue(TelegramBotController.isKeyCompatibleWithProvider("AIzaSyTest1234567890", "gemini_api"))
        assertFalse(TelegramBotController.isKeyCompatibleWithProvider("AIzaSyTest1234567890", "groq"))

        assertFalse(TelegramBotController.isUrlCompatibleWithProvider("https://api.groq.com/openai/v1", "gemini_api"))
        assertTrue(TelegramBotController.isUrlCompatibleWithProvider("https://generativelanguage.googleapis.com/v1beta", "gemini_api"))
        assertFalse(TelegramBotController.isModelCompatibleWithProvider("llama-3.3-70b-versatile", "gemini_api"))
        assertTrue(TelegramBotController.isModelCompatibleWithProvider("gemini-3.5-flash-lite", "gemini_api"))

        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta",
            TelegramBotController.defaultBaseUrlForProvider("gemini_api"),
        )
        assertEquals("gemini-3.5-flash-lite", TelegramBotController.defaultModelForProvider("gemini_api"))
        assertEquals("llama-3.3-70b-versatile", TelegramBotController.defaultModelForProvider("groq"))
    }
}
