package com.example

import com.example.data.ai.WebSearchGroundingClient
import com.example.data.ai.WebSearchItem
import com.example.data.ai.WebSearchReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchGroundingTest {

    private val client = WebSearchGroundingClient()

    @Test
    fun `needsWebSearch skips greetings and self-referential bot questions while keeping factual queries`() {
        assertFalse(client.needsWebSearch("Salom"))
        assertFalse(client.needsWebSearch("Assalomu alaykum!"))
        assertFalse(client.needsWebSearch("Rahmat"))
        assertFalse(client.needsWebSearch("Qanday yaratilgansan?"))
        assertFalse(client.needsWebSearch("Sen kimsan va nima qila olasan?"))

        assertTrue(
            client.needsWebSearch(
                "Samarqand shahridagi Ipak yo'li turizm universitetida nechta ta'lim yo'nalishi mavjud va kirish ballari qancha?"
            )
        )
        assertTrue(client.needsWebSearch("Bugun dollar kursi qancha"))
    }

    @Test
    fun `userRequestedSources detects explicit source requests and suppresses unasked links`() {
        assertFalse(client.userRequestedSources("Samarqand Ipak yo'li universitetida nechta yo'nalish bor?"))
        assertFalse(client.userRequestedSources("Qanday yaratilgansan?"))

        assertTrue(client.userRequestedSources("Ipak yo'li universiteti rasmiy sayti va manbasini ber"))
        assertTrue(client.userRequestedSources("Bunga link yoki havola yuboring"))
        assertTrue(client.userRequestedSources("Qaysi manbalardan olding?"))

        val items = listOf(
            WebSearchItem(
                title = "Ipak yo'li universiteti",
                snippet = "20 ta bakalavr yo'nalishi",
                url = "https://univ-silkroad.uz/uz",
                source = "Web",
            )
        )
        val silentReport = WebSearchReport("Ipak yo'li", items, userAskedForSources = false)
        assertEquals("", client.formatSourcesFooter(silentReport))
        assertTrue(client.formatPromptContext(silentReport).contains("SO'RAMAGAN"))

        val explicitReport = WebSearchReport("Ipak yo'li manba", items, userAskedForSources = true)
        assertTrue(client.formatSourcesFooter(explicitReport).contains("https://univ-silkroad.uz/uz"))
    }

    @Test
    fun `deduplicateAndRank drops social shopping spam and prioritizes official uz domains`() {
        val raw = listOf(
            WebSearchItem("Video dars", "Ipak yo'li", "https://m.youtube.com/watch?v=123", "Web"),
            WebSearchItem("Reel video", "Ipak yo'li", "https://www.instagram.com/reel/abc", "Web"),
            WebSearchItem("Botinka", "Ipak yo'li", "https://www.ebay.com/itm/123", "Web"),
            WebSearchItem("Random blog", "Ipak yo'li universiteti yo'nalishlar", "https://example.org/blog", "Web"),
            WebSearchItem("Rasmiy sahifa", "Ipak yo'li universiteti yo'nalishlar va kirish", "https://univ-silkroad.uz/qabul", "Web"),
            WebSearchItem("Oliy ta'lim vazirligi", "Ipak yo'li universiteti kvotalari", "https://edu.uz/uz/news/1", "Web"),
        )

        val ranked = client.deduplicateAndRank(
            items = raw,
            queryTokens = listOf("ipak", "yoli", "universiteti"),
            allowSocialLinks = false,
        )

        assertFalse(ranked.any { "youtube" in it.url || "instagram" in it.url || "ebay" in it.url })
        assertEquals("https://edu.uz/uz/news/1", ranked[0].url)
        assertEquals("https://univ-silkroad.uz/qabul", ranked[1].url)
    }

    @Test
    fun `extractReadableExcerptFromHtml removes scripts navs footers and keeps content`() {
        val html = """
            <html>
              <head><style>.nav{color:red}</style><script>alert(1)</script></head>
              <body>
                <nav>Home | Menu | Login</nav>
                <main>
                  <h1>Bakalavriat yo'nalishlari</h1>
                  <p>1. Turizm va mehmondo'stlik — 145.6 ball</p>
                  <p>2. Madaniy meros — 132.4 ball</p>
                </main>
                <footer>Copyright 2026</footer>
              </body>
            </html>
        """.trimIndent()

        val excerpt = client.extractReadableExcerptFromHtml(html)
        assertFalse(excerpt.contains("alert(1)"))
        assertFalse(excerpt.contains("Home | Menu"))
        assertFalse(excerpt.contains("Copyright 2026"))
        assertTrue(excerpt.contains("Bakalavriat yo'nalishlari"))
        assertTrue(excerpt.contains("145.6 ball"))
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

    @Test
    fun `buildSearchQuery and isUzbekEducationQuery strip filler words and identify OTM queries`() {
        val raw = "Samarqand shahridagi \"Ipak yo'li\" turizm va madaniy meros xalqaro universitetida nechta va qanday ta'lim yo'nalishlari mavjud? Ushbu ta'lim yo'nalishlari kirish ballari qancha?"
        assertTrue(client.isUzbekEducationQuery(raw))
        assertFalse(client.isUzbekEducationQuery("Bugun ob-havo qanday?"))

        val compact = client.buildSearchQuery(client.normalizeUzbekQuery(raw))
        assertFalse(compact.contains("shahridagi"))
        assertFalse(compact.contains("nechta"))
        assertTrue(compact.contains("Ipak yo'li"))
        assertTrue(compact.contains("kirish ballari"))
    }

    @Test
    fun `matchPortalSlugs matches university slugs and ignores numeric year links`() {
        val samplePortalHtml = """
            <div>
              <a href="/oliygoh/2026">2026 yilgi ballar</a>
              <a href="/oliygoh/toshkent-axborot-texnologiyalari-universiteti">Toshkent axborot texnologiyalari universiteti</a>
              <a href="/oliygoh/ipak-yoli-turizm-va-madaniy-meros-xalqaro-universiteti">Ipak yo'li turizm va madaniy meros xalqaro universiteti</a>
            </div>
        """.trimIndent()
        val matched = client.matchPortalSlugs(
            html = samplePortalHtml,
            hrefRegex = Regex("""href="(/oliygoh/([a-z0-9-]+))"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            baseUrl = "https://infoedu.uz",
            sourceName = "Infoedu",
            tokens = listOf("samarqand", "ipak", "yoli", "turizm", "madaniy", "meros"),
        )
        assertEquals(1, matched.size)
        assertEquals("https://infoedu.uz/oliygoh/ipak-yoli-turizm-va-madaniy-meros-xalqaro-universiteti", matched[0].url)
    }

    @Test
    fun `extractReadableExcerptFromHtml prioritizes main section over large header chrome`() {
        val largeHeader = "<header>${"Menu link ".repeat(200)}</header>"
        val html = """
            <html>
              <body>
                $largeHeader
                <main>
                  <h2>Ipak yo'li universiteti 2026-2027 kirish ballari</h2>
                  <p>Arxeologiya — Grant: 137.2, Kontrakt: 82.5</p>
                  <p>Turizm va mehmondo'stlik — Grant: 158.9, Kontrakt: 112.4</p>
                </main>
              </body>
            </html>
        """.trimIndent()
        val excerpt = client.extractReadableExcerptFromHtml(html)
        assertFalse(excerpt.contains("Menu link"))
        assertTrue(excerpt.contains("137.2"))
        assertTrue(excerpt.contains("158.9"))
    }

    @Test
    fun `image generation vs image search intents route accurately`() {
        assertTrue(client.isImageSearchRequest("Alisher Navoiy rasmini yubor"))
        assertTrue(client.isImageSearchRequest("Menga iPhone 16 Pro Max rasmini topib ber"))
        assertTrue(client.isImageSearchRequest("Ilon Mask rasmi"))
        assertTrue(client.isImageSearchRequest("/rasm Samarqand Registon"))
        assertFalse(client.isImageSearchRequest("Alisher Navoiy rasmini chizib ber"))
        assertFalse(client.isImageSearchRequest("Bu rasmda nima bor?", hasAttachedPhoto = true))

        assertTrue(client.isImageGenerationRequest("Kosmosa uchayotgan mashina rasmini generatsiya qil"))
        assertTrue(client.isImageGenerationRequest("Futbolchi portretini chizib ber"))
        assertTrue(client.isImageGenerationRequest("/imagine sunset over Samarkand"))
        assertTrue(client.isImageGenerationRequest("Buni anime uslubiga o'zgartir", hasAttachedPhoto = true))
        assertFalse(client.isImageGenerationRequest("Ilon Mask rasmini yubor"))
        assertFalse(client.isImageGenerationRequest("Bugun ob-havo qanday?"))
    }

    @Test
    fun `extractImageSearchQuery and parseBingImageCandidates extract clean subject and valid raster urls`() {
        assertEquals(
            "Alisher Navoiy",
            client.extractImageSearchQuery("Menga Alisher Navoiy rasmini topib yubor")
        )
        assertEquals(
            "iPhone 16 Pro Max",
            client.extractImageSearchQuery("iPhone 16 Pro Max rasmini tashla")
        )

        val bingSample = """
            <div>
              murl&quot;:&quot;https://example.com/vector.svg&quot; t&quot;:&quot;Skip SVG&quot;
              murl&quot;:&quot;https://upload.wikimedia.org/wikipedia/commons/a/ab/Alisher_Navoiy.jpg&quot; t&quot;:&quot;Alisher Navoiy portreti&quot;
            </div>
        """.trimIndent()
        val parsed = client.parseBingImageCandidates(bingSample)
        assertEquals(1, parsed.size)
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/a/ab/Alisher_Navoiy.jpg",
            parsed[0].imageUrl
        )
        assertEquals("Alisher Navoiy portreti", parsed[0].title)
    }

    @Test
    fun `parseBingImageCandidates parses iusc async JSON cards skips watermarks and ranks exact query matches first`() {
        val asyncHtml = """
            <div class="imgpt">
              <a class="iusc" m="{&quot;purl&quot;:&quot;https://www.shutterstock.com/photo&quot;,&quot;murl&quot;:&quot;https://image.shutterstock.com/registon.jpg&quot;,&quot;turl&quot;:&quot;https://ts1.mm.bing.net/th?id=OIP.skip&quot;,&quot;t&quot;:&quot;Registon Shutterstock&quot;}"></a>
              <a class="iusc" m="{&quot;purl&quot;:&quot;https://example.org/other&quot;,&quot;murl&quot;:&quot;https://example.org/mosque.jpg&quot;,&quot;turl&quot;:&quot;https://ts1.mm.bing.net/th?id=OIP.other&quot;,&quot;t&quot;:&quot;Architecture photo&quot;}"></a>
              <a class="iusc" m="{&quot;purl&quot;:&quot;https://uz.wikipedia.org/wiki/Registon&quot;,&quot;murl&quot;:&quot;https://upload.wikimedia.org/registon_samarqand.jpg&quot;,&quot;turl&quot;:&quot;https://ts2.mm.bing.net/th?id=OIP.best&quot;,&quot;t&quot;:&quot;Samarqand Registon maydoni&quot;}"></a>
            </div>
        """.trimIndent()

        val candidates = client.parseBingImageCandidates(asyncHtml, "Samarqand Registon")
        assertEquals(2, candidates.size)
        val best = candidates.maxBy { it.score }
        assertEquals("https://upload.wikimedia.org/registon_samarqand.jpg", best.imageUrl)
        assertEquals("https://ts2.mm.bing.net/th?id=OIP.best", best.fallbackUrl)
        assertFalse(candidates.any { "shutterstock" in it.sourceDomain })
    }

    @Test
    fun `short image lookup queries match without excluding normal rasm queries while ignoring photo questions`() {
        assertTrue(client.isImageSearchRequest("Samarqand Registon rasm"))
        assertTrue(client.isImageSearchRequest("BMW M5 foto"))
        assertFalse(client.isImageSearchRequest("Rasmda qaysi bino ko'rsatilgan?"))
        assertEquals("Samarqand Registon", client.extractImageSearchQuery("Samarqand Registon haqida rasm"))
    }

    @Test
    fun `isCurrencyQuery parseCbuRatesJson and parseRssNewsItems extract live official rates and unwrapped news links`() {
        assertTrue(client.isCurrencyQuery("Bugun dollar kursi qancha?"))
        assertFalse(client.isCurrencyQuery("Samarqand ob-havosi"))

        val cbuJson = """
            [
              {"Ccy":"USD","CcyNm_UZ":"AQSH dollari","Nominal":"1","Rate":"12198.58","Diff":"-12.40","Date":"15.12.2026"},
              {"Ccy":"EUR","CcyNm_UZ":"EVRO","Nominal":"1","Rate":"13980.10","Diff":"45.00","Date":"15.12.2026"}
            ]
        """.trimIndent()
        val cbuItems = client.parseCbuRatesJson(cbuJson, "dollar kursi")
        assertEquals(1, cbuItems.size)
        assertTrue(cbuItems[0].pageExcerpt.contains("12198.58"))
        assertTrue(cbuItems[0].pageExcerpt.contains("15.12.2026"))

        val rssXml = """
            <rss><channel><item>
              <title>Yangi ta&#39;lim qarori e&#39;lon qilindi</title>
              <link>https://www.bing.com/news/apiclick.aspx?ref=FexRss&amp;url=https%3a%2f%2fkun.uz%2fnews%2f2026%2f12%2f15%2fqaror&amp;c=abc</link>
              <description>Oliy ta&#39;lim kvotalari tasdiqlandi.</description>
              <pubDate>Tue, 15 Dec 2026 10:00:00 GMT</pubDate>
            </item></channel></rss>
        """.trimIndent()
        val newsItems = client.parseRssNewsItems(rssXml, "BingNews", unwrapBingUrl = true)
        assertEquals(1, newsItems.size)
        assertEquals("https://kun.uz/news/2026/12/15/qaror", newsItems[0].url)
        assertTrue(newsItems[0].title.contains("ta'lim qarori"))
        assertTrue(newsItems[0].snippet.contains("Oliy ta'lim kvotalari"))
    }
}

