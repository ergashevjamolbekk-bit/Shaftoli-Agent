package com.example.core

import com.example.model.DriveFileItem
import java.util.Locale

object UzbekSmartSearch {

    private val STOP_WORDS = setOf(
        "fayl", "faylni", "fayli", "faylini", "fayllar", "fayllarni", "fayllari", "fayllarini",
        "papka", "papkani", "papkasi", "papkasini", "papkadagi", "papkasidagi", "papkasidan", "papkadan",
        "papaka", "papakani", "papakasi", "papakasini", "papakadagi", "papakasidagi", "papakasidan", "papakadan",
        "ichidagi", "ichdagi", "ichida", "ichidan", "ichi", "ichini",
        "jild", "jildni", "jildi", "jildidagi", "hujjat", "hujjatni", "hujjatlar", "hujjatlarni", "rasm", "rasmni",
        "fan", "fani", "fanidan", "fandan", "fanning", "fanini", "fanga", "fanlar", "fanlarim",
        "hamma", "barcha", "hammasi", "hammasini", "bor", "borini", "shu", "usha", "osha", "ushbu",
        "top", "topib", "ber", "bering", "qidir", "izla", "ko'rsat", "korsat", "korsating", "chiqar",
        "yubor", "yubir", "yuboring", "yuborib", "tashla", "tashlab", "jonat", "jonating", "chatga",
        "ulash", "yukla", "yuklab", "ol", "kerak", "och", "ochib", "tahlil", "qil", "qilib",
        "drive", "driveda", "drivedagi", "drayv", "drayvdagi", "google", "menga", "mening",
        "file", "files", "folder", "folders", "find", "search", "show", "send", "please", "iltimos",
        "va", "yoki", "haqida", "bilan", "bln", "dan", "dagi", "ning", "ni", "ga", "da",
        "найди", "файл", "файлы", "папка", "папку", "папки", "документ", "покажи", "отправь", "в"
    )

    private val FOLDER_CONTENTS_CUES = listOf(
        "ichidagi", "ichdagi", "ichida", "ichidan",
        "papkadagi", "papkasidagi", "papakadagi", "papakasidagi",
        "hamma fayl", "barcha fayl", "hammasi", "fayllarni yubor", "fayllarni yubir",
        "fayllarini yubor", "fayllarini yubir", "fayllarni tashla", "fayllarni ber",
        "fayllarni ko'rsat", "fayllarni korsat", "papkasi", "papakasi"
    )

    private val UZBEK_CASE_SUFFIXES = listOf(
        "sidagi", "sidan", "sini", "lari", "lar", "dagi", "ning", "dan", "ini", "ni", "ga", "da", "si"
    )

    private val GENERIC_PLURAL_CONTENT_WORDS = setOf(
        "mavzular", "mavzulari", "mavzularni", "mavzularini",
        "darslar", "darslari", "darslarni", "darslarini",
        "maruzalar", "maruzalari", "maruzalarni", "leksiyalar", "leksiyalarni",
        "materiallar", "materiallari", "materiallarni", "narsalar", "narsalarni"
    )

    data class FolderQuerySplit(
        val folder: DriveFileItem,
        val remainingTopicTokens: List<String>,
        val remainingTopicQuery: String,
        val folderScore: Int,
        val wantsAllContents: Boolean,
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
        return rawTokens.filter { it !in STOP_WORDS }
    }

    fun hasExplicitFolderContentsIntent(query: String): Boolean {
        val norm = normalizeToLatin(query)
        return FOLDER_CONTENTS_CUES.any { cue -> normalizeToLatin(cue) in norm }
    }

    fun matchBestFolderAndRemainingTopic(
        query: String,
        folders: List<DriveFileItem>,
    ): FolderQuerySplit? {
        if (folders.isEmpty()) return null
        val queryTokens = extractMeaningfulTokens(query)
        if (queryTokens.isEmpty()) return null

        var bestSplit: FolderQuerySplit? = null

        for (folder in folders) {
            val folderNorm = normalizeToLatin(folder.name)
            val folderTokens = folderNorm.split(' ').filter { it.isNotBlank() }
            if (folderTokens.isEmpty()) continue

            val usedQueryIndices = mutableSetOf<Int>()
            var totalScore = 0
            var matchedFolderTokens = 0

            // Greedily assign best matching query token for each folder token
            for (fTok in folderTokens) {
                var bestIdx = -1
                var bestTokScore = 0
                for ((idx, qTok) in queryTokens.withIndex()) {
                    if (idx in usedQueryIndices) continue
                    val tokScore = scoreTokenPair(qTok, fTok)
                    if (tokScore > bestTokScore) {
                        bestTokScore = tokScore
                        bestIdx = idx
                    }
                }
                if (bestIdx >= 0 && bestTokScore >= 28) {
                    usedQueryIndices.add(bestIdx)
                    matchedFolderTokens++
                    totalScore += bestTokScore
                }
            }

            if (matchedFolderTokens == 0) continue

            val nonNumericFolderTokens = folderTokens.count { it.any { ch -> ch.isLetter() } }.coerceAtLeast(1)
            val coverage = matchedFolderTokens.toDouble() / nonNumericFolderTokens.toDouble()
            if (coverage >= 0.99 && folderTokens.size > 1) {
                totalScore += 70
            } else if (coverage >= 0.5 && matchedFolderTokens >= 1) {
                totalScore += 20
            }

            // Phrase bonus when multi-word folder name appears sequentially in query
            if (folderTokens.size > 1 && folderNorm in queryTokens.joinToString(" ")) {
                totalScore += 90
            }

            val minRequiredScore = if (folderTokens.size == 1) 42 else 55
            if (totalScore < minRequiredScore) continue

            val remaining = queryTokens.filterIndexed { idx, _ -> idx !in usedQueryIndices }
            val genericOnly = remaining.isNotEmpty() && remaining.all { it in GENERIC_PLURAL_CONTENT_WORDS }
            val wantsAll = remaining.isEmpty() || (genericOnly && hasExplicitFolderContentsIntent(query))

            val candidate = FolderQuerySplit(
                folder = folder,
                remainingTopicTokens = if (wantsAll) emptyList() else remaining,
                remainingTopicQuery = if (wantsAll) "" else remaining.joinToString(" "),
                folderScore = totalScore,
                wantsAllContents = wantsAll,
            )

            if (bestSplit == null ||
                candidate.folderScore > bestSplit.folderScore ||
                (candidate.folderScore == bestSplit.folderScore &&
                    candidate.remainingTopicTokens.size < bestSplit.remainingTopicTokens.size)
            ) {
                bestSplit = candidate
            }
        }

        return bestSplit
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
                val stem = stripUzbekSuffix(norm)
                if (stem != norm && stem.length >= 3) {
                    terms.add(stem)
                    val cyrStem = latinWordToCyrillic(stem)
                    if (cyrStem.isNotBlank()) terms.add(cyrStem)
                }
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
            var bestForTok = 0
            for (nTok in nameTokens) {
                bestForTok = maxOf(bestForTok, scoreTokenPair(qTok, nTok))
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
        return scored.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    private fun scoreTokenPair(queryToken: String, targetToken: String): Int {
        val qVariants = buildTokenVariants(queryToken)
        val tVariants = buildTokenVariants(targetToken)
        var best = 0
        for (qv in qVariants) {
            for (tv in tVariants) {
                val maxEdit = when {
                    qv.length >= 7 && tv.length >= 7 -> 2
                    qv.length >= 4 && tv.length >= 4 -> 1
                    else -> 0
                }
                val candidate = when {
                    tv == qv -> 55
                    tv.startsWith(qv) || qv.startsWith(tv) -> 42
                    qv.length >= 3 && qv in tv -> 36
                    maxEdit > 0 && levenshtein(qv, tv) <= maxEdit -> 32
                    else -> 0
                }
                if (candidate > best) best = candidate
            }
        }
        return best
    }

    private fun stripUzbekSuffix(token: String): String {
        for (suffix in UZBEK_CASE_SUFFIXES) {
            if (token.endsWith(suffix) && token.length - suffix.length >= 4) {
                return token.removeSuffix(suffix)
            }
        }
        return token
    }

    private fun buildTokenVariants(token: String): List<String> {
        val out = linkedSetOf(token)
        for (suffix in UZBEK_CASE_SUFFIXES) {
            if (token.endsWith(suffix) && token.length - suffix.length >= 4) {
                out.add(token.removeSuffix(suffix))
            }
        }
        NUMBER_SYNONYMS[token]?.forEach { out.add(it) }
        NUMBER_SYNONYMS.forEach { (digit, words) ->
            if (token in words) out.add(digit)
        }
        // Common Uzbek/Russian stem & spelling tolerances (x<->h, q<->k)
        for (base in out.toList()) {
            if ('h' in base) out.add(base.replace('h', 'x'))
            if ('x' in base) out.add(base.replace('x', 'h'))
        }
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
