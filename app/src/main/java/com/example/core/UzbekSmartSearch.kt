package com.example.core

import com.example.model.DriveFileItem
import java.util.Locale

object UzbekSmartSearch {

    private val STOP_WORDS = setOf(
        "fayl", "faylni", "fayllar", "fayllarni", "papka", "papkani", "papkalar", "papkalarni",
        "jild", "jildni", "hujjat", "hujjatni", "rasm", "rasmni",
        "top", "topib", "ber", "qidir", "izla", "ko'rsat", "korsat", "och", "tahlil", "qil",
        "drive", "driveda", "drivedagi", "google", "menga", "mening", "file", "files", "folder",
        "folders", "find", "search", "show", "please", "iltimos", "va", "yoki", "haqida",
        "bilan", "bln", "найди", "файл", "папка", "папку", "документ", "покажи", "в"
    )

    private val NUMBER_SYNONYMS: Map<String, List<String>> = mapOf(
        "1" to listOf("bir", "birinchi", "1chi", "1-chi", "odin", "pervy", "pervyy"),
        "2" to listOf("ikki", "ikkinchi", "2chi", "2-chi", "dva", "vtoroy"),
        "3" to listOf("uch", "uchinchi", "3chi", "3-chi", "tri", "tretiy"),
        "4" to listOf("to'rt", "tort", "to'rtinchi", "tortinchi", "4chi", "chetyre", "chetvertyy"),
        "5" to listOf("besh", "beshinchi", "5chi", "pyat", "pyatyy"),
        "6" to listOf("olti", "oltinchi", "6chi", "shest", "shestoy"),
        "7" to listOf("yetti", "yettinchi", "7chi", "sem", "sedmoy"),
        "8" to listOf("sakkiz", "sakkizinchi", "8chi", "vosem", "vosmoy"),
        "9" to listOf("to'qqiz", "toqqiz", "to'qqizinchi", "9chi", "devyat", "devyatyy"),
        "10" to listOf("o'n", "on", "o'ninchi", "oninchi", "10chi", "desyat", "desyatyy"),
    )

    private val CYRILLIC_TO_LATIN: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d",
        'е' to "e", 'ё' to "yo", 'ж' to "j", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
        'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
        'у' to "u", 'ф' to "f", 'х' to "x", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "",
        'э' to "e", 'ю' to "yu", 'я' to "ya",
        'ў' to "o", 'қ' to "q", 'ғ' to "g", 'ҳ' to "h",
    )

    private val LATIN_CHAR_TO_CYRILLIC: Map<Char, Char> = mapOf(
        'a' to 'а', 'b' to 'б', 'c' to 'с', 'd' to 'д', 'e' to 'е',
        'f' to 'ф', 'g' to 'г', 'h' to 'ҳ', 'i' to 'и', 'j' to 'ж',
        'k' to 'к', 'l' to 'л', 'm' to 'м', 'n' to 'н', 'o' to 'о',
        'p' to 'п', 'q' to 'қ', 'r' to 'р', 's' to 'с', 't' to 'т',
        'u' to 'у', 'v' to 'в', 'w' to 'в', 'x' to 'х', 'y' to 'й',
        'z' to 'з',
    )

    fun normalizeToLatin(input: String): String {
        val sb = StringBuilder(input.length)
        for (rawCh in input.lowercase(Locale.ROOT)) {
            when {
                rawCh in CYRILLIC_TO_LATIN -> sb.append(CYRILLIC_TO_LATIN[rawCh])
                rawCh == '\'' || rawCh == '’' || rawCh == '`' || rawCh == 'ʻ' || rawCh == 'ʼ' -> Unit
                rawCh.isLetterOrDigit() -> sb.append(rawCh)
                else -> sb.append(' ')
            }
        }
        return sb.toString()
            .replace("kh", "x")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun latinWordToCyrillic(word: String): String {
        val clean = word.lowercase(Locale.ROOT)
            .replace("shch", "щ")
            .replace("o'", "ў")
            .replace("o’", "ў")
            .replace("oʻ", "ў")
            .replace("g'", "ғ")
            .replace("g’", "ғ")
            .replace("gʻ", "ғ")
            .replace("sh", "ш")
            .replace("ch", "ч")
            .replace("yo", "ё")
            .replace("yu", "ю")
            .replace("ya", "я")
            .replace("ye", "е")
            .replace("ts", "ц")
        val out = StringBuilder(clean.length)
        for (ch in clean) {
            out.append(LATIN_CHAR_TO_CYRILLIC[ch] ?: ch)
        }
        return out.toString()
    }

    fun extractMeaningfulTokens(query: String): List<String> {
        val rawTokens = normalizeToLatin(query)
            .split(' ')
            .filter { it.isNotBlank() }
        val filtered = rawTokens.filter { it !in STOP_WORDS }
        return if (filtered.isNotEmpty()) filtered else rawTokens
    }

    /**
     * Generates Latin + Cyrillic + raw search terms for Drive API `name contains` / `fullText contains` OR queries.
     */
    fun expandDriveApiTerms(query: String): List<String> {
        val terms = linkedSetOf<String>()
        val rawTokens = query.trim()
            .replace('_', ' ')
            .replace('-', ' ')
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        for (t in rawTokens) {
            val norm = normalizeToLatin(t)
            if (norm in STOP_WORDS) continue
            if (t.length >= 2 || t.all { it.isDigit() }) {
                terms.add(t)
            }
            if (norm.length >= 2 || norm.all { it.isDigit() }) {
                terms.add(norm)
                val cyr = latinWordToCyrillic(norm)
                if (cyr.isNotBlank() && cyr != norm) {
                    terms.add(cyr)
                }
                // Uzbek Cyrillic often uses 'х' instead of 'ҳ' or 'к' instead of 'қ'
                if ('ҳ' in cyr) terms.add(cyr.replace('ҳ', 'х'))
                if ('қ' in cyr) terms.add(cyr.replace('қ', 'к'))
            }
            // Add synonym numbers if query uses word or digit
            NUMBER_SYNONYMS[norm]?.take(2)?.forEach { syn ->
                terms.add(syn)
                terms.add(latinWordToCyrillic(syn))
            }
            NUMBER_SYNONYMS.forEach { (digit, words) ->
                if (norm in words) {
                    terms.add(digit)
                }
            }
        }
        return terms.take(10)
    }

    fun scoreDriveFile(query: String, file: DriveFileItem): Int {
        val normQuery = normalizeToLatin(query)
        if (normQuery.isBlank()) return 1

        val tokens = extractMeaningfulTokens(query)
        if (tokens.isEmpty()) return 1

        val normName = normalizeToLatin(file.name)
        val compactQuery = tokens.joinToString("")
        val compactName = normName.replace(" ", "")

        var score = 0

        // Exact normalized substring match (e.g. "3 mavzu" matches "3_mavzu.pdf" -> "3 mavzu pdf")
        val normalizedQueryPhrase = tokens.joinToString(" ")
        if (normalizedQueryPhrase in normName) {
            score += 140
        }
        if (compactQuery.length >= 2 && compactQuery in compactName) {
            score += 120
        }

        val nameTokens = normName.split(' ').filter { it.isNotBlank() }
        var matchedTokens = 0

        for (qTok in tokens) {
            val qVariants = buildTokenVariants(qTok)
            var bestForTok = 0

            for (nTok in nameTokens) {
                for (variant in qVariants) {
                    when {
                        nTok == variant -> bestForTok = maxOf(bestForTok, 55)
                        nTok.startsWith(variant) || variant.startsWith(nTok) -> bestForTok = maxOf(bestForTok, 42)
                        variant.length >= 2 && variant in nTok -> bestForTok = maxOf(bestForTok, 36)
                        variant.length >= 4 && nTok.length >= 4 && levenshtein(variant, nTok) <= 2 -> {
                            bestForTok = maxOf(bestForTok, 28)
                        }
                    }
                }
            }

            if (bestForTok == 0 && qTok.length >= 2 && qTok in compactName) {
                bestForTok = 30
            }

            if (bestForTok > 0) {
                matchedTokens++
                score += bestForTok
            }
        }

        if (matchedTokens == tokens.size && tokens.size > 1) {
            score += 65
        }

        return score
    }

    fun rankFilesHeuristically(query: String, files: List<DriveFileItem>): List<DriveFileItem> {
        if (query.isBlank()) return files
        val scored = files.map { it to scoreDriveFile(query, it) }
        val positive = scored.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        return positive
    }

    private fun buildTokenVariants(token: String): List<String> {
        val out = linkedSetOf(token)
        NUMBER_SYNONYMS[token]?.forEach { out.add(it) }
        NUMBER_SYNONYMS.forEach { (digit, words) ->
            if (token in words) out.add(digit)
        }
        // Common Uzbek/Russian stem & spelling tolerances (x<->h, q<->k)
        if ('h' in token) out.add(token.replace('h', 'x'))
        if ('x' in token) out.add(token.replace('x', 'h'))
        return out.toList()
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val dp = IntArray(n + 1) { it }
        for (i in 1..m) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..n) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[n]
    }
}
