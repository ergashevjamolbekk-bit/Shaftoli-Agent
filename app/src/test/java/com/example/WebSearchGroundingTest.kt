package com.example

import com.example.data.ai.WebSearchGroundingClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchGroundingTest {

    private val client = WebSearchGroundingClient()

    @Test
    fun `needsWebSearch skips pure greetings and accepts factual Uzbek questions`() {
        assertFalse(client.needsWebSearch("Salom"))
        assertFalse(client.needsWebSearch("Assalomu alaykum!"))
        assertFalse(client.needsWebSearch("Rahmat"))

        assertTrue(
            client.needsWebSearch(
                "Samarqand shahridagi Ipak yo'li turizm universitetida nechta ta'lim yo'nalishi mavjud va kirish ballari qancha?"
            )
        )
        assertTrue(client.needsWebSearch("Bugun dollar kursi qancha"))
    }

    @Test
    fun `parseDuckDuckGoHtml extracts real links and snippets`() {
        val sampleHtml = """
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Funiv-silkroad.uz%2Fyonalishlar&amp;rut=1">
                Ipak yo&#39;li universiteti ta&#39;lim yo&#39;nalishlari
              </a>
              <a class="result__snippet" href="#">Universitetda 20 dan ortiq bakalavr &amp; magistratura yo'nalishlari mavjud.</a>
            </div>
        """.trimIndent()

        val parsed = client.parseDuckDuckGoHtml(sampleHtml)
        assertEquals(1, parsed.size)
        assertEquals("https://univ-silkroad.uz/yonalishlar", parsed[0].url)
        assertEquals("Ipak yo'li universiteti ta'lim yo'nalishlari", parsed[0].title)
        assertTrue(parsed[0].snippet.contains("20 dan ortiq"))
    }
}
