package com.example.data.repository

import android.util.Base64
import android.util.Log
import com.example.core.DriveFileActions
import com.example.core.UzbekSmartSearch
import com.example.model.CalendarEventItem
import com.example.model.ContactItem
import com.example.model.DriveFileItem
import com.example.model.GmailMessageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkspaceUnauthorizedException(message: String) : IOException(message)

class WorkspaceApiDisabledException(
    val apiService: String,
    val activationUrl: String,
    message: String,
) : IOException(message)

data class DriveFolderSearchResult(
    val matchedFolder: DriveFileItem?,
    val folderChildren: List<DriveFileItem>,
    val matchedItems: List<DriveFileItem>,
    val wantsAllFolderContents: Boolean,
)

class GoogleWorkspaceApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "WorkspaceApiClient"
        private const val MAX_INLINE_BYTES = 15 * 1024 * 1024 // Keep safely under Gemini 20MB limit
        private const val MAX_LOCAL_FILE_BYTES = 35 * 1024 * 1024
        private const val FOLDER_CACHE_TTL_MS = 90_000L
        private val ACTIVATION_URL_REGEX = Regex("https://console\\.developers\\.google\\.com/apis/api/[^\\s\"']+")
    }

    @Volatile
    private var cachedFolders: List<DriveFileItem> = emptyList()

    @Volatile
    private var cachedFoldersTokenHash: Int = 0

    @Volatile
    private var cachedFoldersAtMs: Long = 0L

    private fun executeGet(url: String, accessToken: String): String {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (response.code == 401) {
                throw WorkspaceUnauthorizedException("Google Workspace tokeni eskirgan (401). Qayta ruxsat bering.")
            }
            if (!response.isSuccessful) {
                throwIfApiDisabled(bodyStr, url)
                val errMsg = parseGoogleErrorMessage(bodyStr) ?: "HTTP ${response.code}"
                throw IOException("Workspace API xatoligi: $errMsg")
            }
            return bodyStr
        }
    }

    private fun executeGetBytes(
        url: String,
        accessToken: String,
        maxBytes: Int = MAX_INLINE_BYTES,
    ): ByteArray {
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (response.code == 401) {
                throw WorkspaceUnauthorizedException("Google Workspace tokeni eskirgan (401). Qayta ruxsat bering.")
            }
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                throwIfApiDisabled(errBody, url)
                val errMsg = parseGoogleErrorMessage(errBody) ?: "HTTP ${response.code}"
                throw IOException("Faylni yuklab olishda xatolik: $errMsg")
            }
            val body = response.body ?: throw IOException("Bo'sh javob")
            val contentLen = body.contentLength()
            if (contentLen > maxBytes) {
                throw IOException("Fayl hajmi juda katta (${contentLen / (1024 * 1024)} MB). Maksimal ${maxBytes / (1024 * 1024)} MB qo'llab-quvvatlanadi.")
            }
            val bytes = body.bytes()
            if (bytes.size > maxBytes) {
                throw IOException("Fayl hajmi ${maxBytes / (1024 * 1024)} MB dan oshib ketdi.")
            }
            return bytes
        }
    }

    private fun throwIfApiDisabled(rawBody: String, requestUrl: String) {
        val msg = parseGoogleErrorMessage(rawBody) ?: rawBody
        val lower = msg.lowercase(Locale.ROOT)
        if ("has not been used in project" in lower || "is disabled" in lower || "service_disabled" in rawBody.lowercase(Locale.ROOT)) {
            val apiName = when {
                "gmail" in requestUrl -> "Gmail API"
                "drive" in requestUrl -> "Google Drive API"
                "calendar" in requestUrl -> "Google Calendar API"
                "people" in requestUrl -> "Google People (Contacts) API"
                else -> "Google Workspace API"
            }
            val extractedUrl = ACTIVATION_URL_REGEX.find(rawBody)?.value
                ?: "https://console.developers.google.com/apis/library?project=1018588534816"
            throw WorkspaceApiDisabledException(
                apiService = apiName,
                activationUrl = extractedUrl,
                message = "$apiName Google Cloud loyihada (1018588534816) hali yoqilmagan. Pastdagi tugma orqali Google Cloud Console-da yoqing va qayta urinib ko'ring.",
            )
        }
    }

    private fun parseGoogleErrorMessage(raw: String): String? {
        return try {
            JSONObject(raw).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    // --- GMAIL API ---

    suspend fun listGmailMessages(
        accessToken: String,
        query: String = "",
        maxResults: Int = 10,
    ): List<GmailMessageItem> = withContext(Dispatchers.IO) {
        val urlBuilder = "https://gmail.googleapis.com/gmail/v1/users/me/messages"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("maxResults", maxResults.coerceIn(1, 20).toString())
        if (query.isNotBlank()) {
            urlBuilder.addQueryParameter("q", query.trim())
        }
        val listJson = JSONObject(executeGet(urlBuilder.build().toString(), accessToken))
        val messagesArray = listJson.optJSONArray("messages") ?: return@withContext emptyList()

        val result = mutableListOf<GmailMessageItem>()
        for (i in 0 until messagesArray.length()) {
            val id = messagesArray.getJSONObject(i).optString("id")
            if (id.isBlank()) continue
            try {
                val msgUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=full"
                val msgJson = JSONObject(executeGet(msgUrl, accessToken))
                val threadId = msgJson.optString("threadId")
                val snippet = decodeHtmlEntities(msgJson.optString("snippet"))
                val payload = msgJson.optJSONObject("payload")
                val headers = payload?.optJSONArray("headers")
                var subject = "(Mavzusiz)"
                var from = "Noma'lum jo'natuvchi"
                var date = ""
                if (headers != null) {
                    for (h in 0 until headers.length()) {
                        val header = headers.getJSONObject(h)
                        when (header.optString("name").lowercase(Locale.ROOT)) {
                            "subject" -> subject = header.optString("value").ifBlank { "(Mavzusiz)" }
                            "from" -> from = header.optString("value").ifBlank { "Noma'lum" }
                            "date" -> date = header.optString("value")
                        }
                    }
                }
                val extractedBody = extractGmailBody(payload).ifBlank { snippet }
                result.add(
                    GmailMessageItem(
                        id = id,
                        threadId = threadId,
                        subject = subject,
                        from = from,
                        date = date,
                        snippet = snippet,
                        body = extractedBody.take(12000),
                    )
                )
            } catch (e: WorkspaceUnauthorizedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Skipping message $id: ${e.message}")
            }
        }
        result
    }

    private fun extractGmailBody(payload: JSONObject?): String {
        if (payload == null) return ""
        val mimeType = payload.optString("mimeType")
        val bodyData = payload.optJSONObject("body")?.optString("data").orEmpty()
        if (mimeType == "text/plain" && bodyData.isNotBlank()) {
            return decodeBase64Url(bodyData)
        }
        val parts = payload.optJSONArray("parts")
        if (parts != null) {
            var htmlFallback = ""
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                val partMime = part.optString("mimeType")
                if (partMime == "text/plain") {
                    val data = part.optJSONObject("body")?.optString("data").orEmpty()
                    if (data.isNotBlank()) return decodeBase64Url(data)
                } else if (partMime == "text/html" && htmlFallback.isBlank()) {
                    val data = part.optJSONObject("body")?.optString("data").orEmpty()
                    if (data.isNotBlank()) htmlFallback = stripHtmlTags(decodeBase64Url(data))
                } else if (partMime.startsWith("multipart/")) {
                    val nested = extractGmailBody(part)
                    if (nested.isNotBlank()) return nested
                }
            }
            if (htmlFallback.isNotBlank()) return htmlFallback
        }
        if (bodyData.isNotBlank()) {
            val decoded = decodeBase64Url(bodyData)
            return if (mimeType == "text/html") stripHtmlTags(decoded) else decoded
        }
        return ""
    }

    private fun decodeBase64Url(encoded: String): String {
        return try {
            val bytes = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun stripHtmlTags(html: String): String {
        return decodeHtmlEntities(
            html.replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("[ \\t]+"), " ")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        )
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
    }

    // --- GOOGLE DRIVE API ---

    private fun buildMimeClause(mimeFilter: String?): String? = when (mimeFilter) {
        "folder" -> "mimeType = 'application/vnd.google-apps.folder'"
        "image" -> "mimeType contains 'image/'"
        "pdf" -> "mimeType = 'application/pdf'"
        "doc" -> "(mimeType contains 'document' or mimeType contains 'spreadsheet' or mimeType contains 'presentation' or mimeType contains 'text/')"
        else -> null
    }

    private fun fetchDriveQuery(
        accessToken: String,
        qParam: String,
        pageSize: Int,
    ): List<DriveFileItem> {
        val url = "https://www.googleapis.com/drive/v3/files"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("q", qParam)
            .addQueryParameter("pageSize", pageSize.coerceIn(1, 200).toString())
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("fields", "files(id,name,mimeType,size,modifiedTime,webViewLink,thumbnailLink,parents)")
            .build()
            .toString()

        val json = JSONObject(executeGet(url, accessToken))
        val files = json.optJSONArray("files") ?: return emptyList()
        val list = mutableListOf<DriveFileItem>()
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            val parentsJson = f.optJSONArray("parents")
            val parents = if (parentsJson != null) {
                List(parentsJson.length()) { idx -> parentsJson.optString(idx) }.filter { it.isNotBlank() }
            } else {
                emptyList()
            }
            list.add(
                DriveFileItem(
                    id = f.optString("id"),
                    name = f.optString("name", "Nomsiz fayl"),
                    mimeType = f.optString("mimeType", "application/octet-stream"),
                    sizeBytes = f.optString("size", "0").toLongOrNull() ?: 0L,
                    modifiedTime = f.optString("modifiedTime"),
                    webViewLink = f.optString("webViewLink").takeIf { it.isNotBlank() },
                    thumbnailLink = f.optString("thumbnailLink").takeIf { it.isNotBlank() },
                    parents = parents,
                )
            )
        }
        return list
    }

    suspend fun listAllFolders(
        accessToken: String,
        forceRefresh: Boolean = false,
    ): List<DriveFileItem> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val tokenHash = accessToken.hashCode()
        if (!forceRefresh &&
            cachedFolders.isNotEmpty() &&
            cachedFoldersTokenHash == tokenHash &&
            (now - cachedFoldersAtMs) < FOLDER_CACHE_TTL_MS
        ) {
            return@withContext cachedFolders
        }
        val folders = fetchDriveQuery(
            accessToken = accessToken,
            qParam = "trashed = false and mimeType = 'application/vnd.google-apps.folder'",
            pageSize = 150,
        )
        cachedFolders = folders
        cachedFoldersTokenHash = tokenHash
        cachedFoldersAtMs = now
        folders
    }

    suspend fun listDriveCandidatePool(
        accessToken: String,
        query: String = "",
        mimeFilter: String? = null,
        maxCandidates: Int = 80,
    ): List<DriveFileItem> = withContext(Dispatchers.IO) {
        val mimeClause = buildMimeClause(mimeFilter)
        val recentClauses = mutableListOf("trashed = false")
        if (mimeClause != null) recentClauses.add(mimeClause)

        val expandedTerms = if (query.isNotBlank()) UzbekSmartSearch.expandDriveApiTerms(query) else emptyList()

        coroutineScope {
            val recentDeferred = async {
                fetchDriveQuery(
                    accessToken = accessToken,
                    qParam = recentClauses.joinToString(" and "),
                    pageSize = maxCandidates.coerceIn(20, 90),
                )
            }
            val targetedDeferred = if (expandedTerms.isNotEmpty()) {
                async {
                    try {
                        val orParts = expandedTerms.flatMap { rawTerm ->
                            val esc = rawTerm.replace("'", "\\'")
                            listOf("name contains '$esc'", "fullText contains '$esc'")
                        }
                        val targetClauses = mutableListOf(
                            "trashed = false",
                            "(${orParts.joinToString(" or ")})"
                        )
                        if (mimeClause != null) targetClauses.add(mimeClause)
                        fetchDriveQuery(
                            accessToken = accessToken,
                            qParam = targetClauses.joinToString(" and "),
                            pageSize = 40,
                        )
                    } catch (e: WorkspaceUnauthorizedException) {
                        throw e
                    } catch (e: WorkspaceApiDisabledException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            } else {
                null
            }

            val recent = recentDeferred.await()
            val targeted = targetedDeferred?.await().orEmpty()
            val merged = (targeted + recent).distinctBy { it.id }

            if (query.isBlank()) {
                (merged.filter { it.isFolder } + merged.filterNot { it.isFolder }).take(maxCandidates)
            } else {
                val heuristicHits = UzbekSmartSearch.rankFilesHeuristically(query, merged)
                val hitIds = heuristicHits.map { it.id }.toSet()
                val rest = merged.filterNot { it.id in hitIds }
                (heuristicHits + rest).take(maxCandidates)
            }
        }
    }

    suspend fun searchDriveFiles(
        accessToken: String,
        query: String = "",
        mimeFilter: String? = null,
        parentFolderId: String? = null,
        pageSize: Int = 30,
    ): List<DriveFileItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) {
            if (!parentFolderId.isNullOrBlank()) {
                val escapedParent = parentFolderId.replace("'", "\\'")
                val clauses = mutableListOf("trashed = false", "'$escapedParent' in parents")
                buildMimeClause(mimeFilter)?.let { clauses.add(it) }
                val children = fetchDriveQuery(accessToken, clauses.joinToString(" and "), pageSize)
                return@withContext children.filter { it.isFolder } + children.filterNot { it.isFolder }
            }
            if (mimeFilter == null) {
                return@withContext coroutineScope {
                    val foldersDeferred = async {
                        fetchDriveQuery(
                            accessToken = accessToken,
                            qParam = "trashed = false and mimeType = 'application/vnd.google-apps.folder'",
                            pageSize = 20,
                        )
                    }
                    val itemsDeferred = async {
                        fetchDriveQuery(
                            accessToken = accessToken,
                            qParam = "trashed = false",
                            pageSize = pageSize,
                        )
                    }
                    val folders = foldersDeferred.await()
                    val allItems = itemsDeferred.await()
                    val merged = (folders + allItems).distinctBy { it.id }
                    merged.filter { it.isFolder } + merged.filterNot { it.isFolder }
                }
            }
            val clauses = mutableListOf("trashed = false")
            buildMimeClause(mimeFilter)?.let { clauses.add(it) }
            return@withContext fetchDriveQuery(accessToken, clauses.joinToString(" and "), pageSize)
        }
        val pool = listDriveCandidatePool(accessToken, query, mimeFilter, maxCandidates = 80)
        val ranked = UzbekSmartSearch.rankFilesHeuristically(query, pool)
        if (ranked.isNotEmpty()) ranked.take(pageSize) else emptyList()
    }

    suspend fun listDriveFolderContents(
        accessToken: String,
        folderId: String,
        pageSize: Int = 50,
    ): List<DriveFileItem> = withContext(Dispatchers.IO) {
        val escaped = folderId.replace("'", "\\'")
        val items = fetchDriveQuery(
            accessToken = accessToken,
            qParam = "trashed = false and '$escaped' in parents",
            pageSize = pageSize,
        )
        items.filter { it.isFolder } + items.filterNot { it.isFolder }
    }

    suspend fun smartSearchDriveWithFolders(
        accessToken: String,
        query: String,
        maxResults: Int = 15,
    ): DriveFolderSearchResult = withContext(Dispatchers.IO) {
        val allFolders = listAllFolders(accessToken)
        val split = UzbekSmartSearch.matchBestFolderAndRemainingTopic(query, allFolders)

        if (split != null) {
            val directChildren = listDriveFolderContents(accessToken, split.folder.id, pageSize = 80)
            val explicitFolderIntent = UzbekSmartSearch.hasExplicitFolderContentsIntent(query)

            if (split.wantsAllContents || (explicitFolderIntent && split.remainingTopicTokens.isEmpty())) {
                val combined = (listOf(split.folder) + directChildren).distinctBy { it.id }
                return@withContext DriveFolderSearchResult(
                    matchedFolder = split.folder,
                    folderChildren = directChildren,
                    matchedItems = combined.take(maxResults),
                    wantsAllFolderContents = true,
                )
            }

            // User named a subject folder AND a topic inside it (e.g. "iqtisodiyot nazariyasidan 3-mavzu")
            val topicQuery = split.remainingTopicQuery
            val directMatches = UzbekSmartSearch.rankFilesHeuristically(topicQuery, directChildren)
            if (directMatches.isNotEmpty()) {
                return@withContext DriveFolderSearchResult(
                    matchedFolder = split.folder,
                    folderChildren = directChildren,
                    matchedItems = directMatches.take(maxResults),
                    wantsAllFolderContents = false,
                )
            }

            // Check 1 level of subfolders inside the subject folder in parallel
            val subfolders = directChildren.filter { it.isFolder }.take(6)
            val nestedChildren = if (subfolders.isNotEmpty()) {
                coroutineScope {
                    subfolders.map { sub ->
                        async {
                            runCatching { listDriveFolderContents(accessToken, sub.id, pageSize = 50) }
                                .getOrDefault(emptyList())
                        }
                    }.awaitAll().flatten()
                }
            } else {
                emptyList()
            }

            val allScopedCandidates = (directChildren + nestedChildren).distinctBy { it.id }
            val nestedMatches = UzbekSmartSearch.rankFilesHeuristically(topicQuery, allScopedCandidates)
            return@withContext DriveFolderSearchResult(
                matchedFolder = split.folder,
                folderChildren = allScopedCandidates,
                matchedItems = nestedMatches.take(maxResults),
                wantsAllFolderContents = false,
            )
        }

        // No specific subject folder matched -> search general Drive pool
        val pool = listDriveCandidatePool(accessToken, query, maxCandidates = 80)
        val heuristic = UzbekSmartSearch.rankFilesHeuristically(query, pool)
        DriveFolderSearchResult(
            matchedFolder = null,
            folderChildren = pool,
            matchedItems = heuristic.take(maxResults),
            wantsAllFolderContents = false,
        )
    }

    suspend fun downloadDriveFileForAnalysis(
        accessToken: String,
        file: DriveFileItem,
    ): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
        when {
            file.isFolder -> {
                val children = listDriveFolderContents(accessToken, file.id, pageSize = 50)
                val summaryText = buildString {
                    appendLine("Papka nomi: ${file.name}")
                    appendLine("Ichidagi elementlar soni: ${children.size}")
                    if (children.isEmpty()) {
                        appendLine("Bu papka hozircha bo'sh.")
                    } else {
                        appendLine("\nTarkibi:")
                        children.forEachIndexed { idx, child ->
                            val kind = if (child.isFolder) "Papka" else child.mimeType.substringAfterLast('/')
                            val sizePart = if (child.sizeBytes > 0) " • ${child.sizeBytes} bayt" else ""
                            appendLine("${idx + 1}. ${child.name} ($kind$sizePart)")
                        }
                    }
                }
                summaryText.toByteArray(Charsets.UTF_8) to "text/plain"
            }
            file.mimeType == "application/vnd.google-apps.document" ||
                file.mimeType == "application/vnd.google-apps.presentation" -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=text/plain"
                executeGetBytes(url, accessToken) to "text/plain"
            }
            file.mimeType == "application/vnd.google-apps.spreadsheet" -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=text/csv"
                executeGetBytes(url, accessToken) to "text/csv"
            }
            file.mimeType == "application/vnd.google-apps.drawing" -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=image/png"
                executeGetBytes(url, accessToken) to "image/png"
            }
            else -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}?alt=media"
                executeGetBytes(url, accessToken) to file.mimeType
            }
        }
    }

    /**
     * Downloads the actual file (or exports Google Workspace files to PDF/XLSX/PNG,
     * or packages folder files into a ZIP archive) suitable for saving or sharing.
     */
    suspend fun downloadDriveFileForLocalUse(
        accessToken: String,
        file: DriveFileItem,
    ): Triple<ByteArray, String, String> = withContext(Dispatchers.IO) {
        if (file.isFolder) {
            val children = listDriveFolderContents(accessToken, file.id, pageSize = 25)
                .filterNot { it.isFolder }
                .take(15)
            if (children.isEmpty()) {
                throw IOException("Papkada yuklab olish uchun fayllar topilmadi.")
            }
            val baos = ByteArrayOutputStream()
            val usedNames = mutableSetOf<String>()
            var totalPackedBytes = 0
            ZipOutputStream(baos).use { zos ->
                for (child in children) {
                    val (childBytes, _, childName) = downloadSingleLocalFile(accessToken, child)
                    totalPackedBytes += childBytes.size
                    if (totalPackedBytes > MAX_LOCAL_FILE_BYTES) {
                        throw IOException("Papka hajmi ${MAX_LOCAL_FILE_BYTES / (1024 * 1024)} MB limitidan oshib ketdi.")
                    }
                    var uniqueName = childName
                    var counter = 2
                    while (!usedNames.add(uniqueName)) {
                        val dotIdx = childName.lastIndexOf('.')
                        uniqueName = if (dotIdx > 0) {
                            "${childName.substring(0, dotIdx)}_$counter${childName.substring(dotIdx)}"
                        } else {
                            "${childName}_$counter"
                        }
                        counter++
                    }
                    zos.putNextEntry(ZipEntry(uniqueName))
                    zos.write(childBytes)
                    zos.closeEntry()
                }
            }
            val cleanZipName = DriveFileActions.sanitizeFileName(file.name, "application/zip")
            return@withContext Triple(baos.toByteArray(), "application/zip", cleanZipName)
        }
        downloadSingleLocalFile(accessToken, file)
    }

    private fun downloadSingleLocalFile(
        accessToken: String,
        file: DriveFileItem,
    ): Triple<ByteArray, String, String> {
        return when (file.mimeType) {
            "application/vnd.google-apps.document",
            "application/vnd.google-apps.presentation" -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=application/pdf"
                val bytes = executeGetBytes(url, accessToken, MAX_LOCAL_FILE_BYTES)
                val outName = DriveFileActions.sanitizeFileName(file.name, "application/pdf")
                Triple(bytes, "application/pdf", outName)
            }
            "application/vnd.google-apps.spreadsheet" -> {
                val exportMime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=$exportMime"
                val bytes = executeGetBytes(url, accessToken, MAX_LOCAL_FILE_BYTES)
                val outName = DriveFileActions.sanitizeFileName(file.name, exportMime)
                Triple(bytes, exportMime, outName)
            }
            "application/vnd.google-apps.drawing" -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}/export?mimeType=image/png"
                val bytes = executeGetBytes(url, accessToken, MAX_LOCAL_FILE_BYTES)
                val outName = DriveFileActions.sanitizeFileName(file.name, "image/png")
                Triple(bytes, "image/png", outName)
            }
            else -> {
                val url = "https://www.googleapis.com/drive/v3/files/${file.id}?alt=media"
                val bytes = executeGetBytes(url, accessToken, MAX_LOCAL_FILE_BYTES)
                val resolvedMime = file.mimeType.ifBlank { "application/octet-stream" }
                val outName = DriveFileActions.sanitizeFileName(file.name, resolvedMime)
                Triple(bytes, resolvedMime, outName)
            }
        }
    }

    // --- GOOGLE CALENDAR API ---

    suspend fun getCalendarEvents(
        accessToken: String,
        dayOffset: Int = 0,
        daysSpan: Int = 1,
    ): List<CalendarEventItem> = withContext(Dispatchers.IO) {
        val tz = TimeZone.getDefault()
        val calStart = Calendar.getInstance(tz).apply {
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val calEnd = (calStart.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, daysSpan.coerceIn(1, 7))
        }
        val isoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = tz
        }
        val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("timeMin", isoFormatter.format(calStart.time))
            .addQueryParameter("timeMax", isoFormatter.format(calEnd.time))
            .addQueryParameter("singleEvents", "true")
            .addQueryParameter("orderBy", "startTime")
            .addQueryParameter("maxResults", "25")
            .build()
            .toString()

        val json = JSONObject(executeGet(url, accessToken))
        val items = json.optJSONArray("items") ?: return@withContext emptyList()
        val list = mutableListOf<CalendarEventItem>()
        for (i in 0 until items.length()) {
            val ev = items.getJSONObject(i)
            val startObj = ev.optJSONObject("start")
            val endObj = ev.optJSONObject("end")
            val startDateTime = startObj?.optString("dateTime").orEmpty()
            val endDateTime = endObj?.optString("dateTime").orEmpty()
            val startDate = startObj?.optString("date").orEmpty()
            val isAllDay = startDateTime.isBlank() && startDate.isNotBlank()
            val startDisp = if (isAllDay) "$startDate (Kun bo'yi)" else formatIsoTime(startDateTime)
            val endDisp = if (isAllDay) "" else formatIsoTime(endDateTime)
            list.add(
                CalendarEventItem(
                    id = ev.optString("id"),
                    summary = ev.optString("summary", "Rejalashtirilgan tadbir"),
                    description = ev.optString("description").takeIf { it.isNotBlank() },
                    location = ev.optString("location").takeIf { it.isNotBlank() },
                    startDisplay = startDisp,
                    endDisplay = endDisp,
                    allDay = isAllDay,
                )
            )
        }
        list
    }

    private fun formatIsoTime(iso: String): String {
        if (iso.length >= 16 && iso.contains('T')) {
            val datePart = iso.substring(5, 10)
            val timePart = iso.substring(11, 16)
            return "$datePart • $timePart"
        }
        return iso
    }

    // --- GOOGLE PEOPLE (CONTACTS) API ---

    suspend fun searchContacts(
        accessToken: String,
        query: String = "",
    ): List<ContactItem> = withContext(Dispatchers.IO) {
        val contacts = mutableListOf<ContactItem>()
        if (query.isNotBlank()) {
            val searchUrl = "https://people.googleapis.com/v1/people:searchContacts"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("query", query.trim())
                .addQueryParameter("readMask", "names,emailAddresses,phoneNumbers,organizations,photos")
                .addQueryParameter("pageSize", "20")
                .build()
                .toString()
            val searchJson = JSONObject(executeGet(searchUrl, accessToken))
            val results = searchJson.optJSONArray("results")
            if (results != null) {
                for (i in 0 until results.length()) {
                    val person = results.getJSONObject(i).optJSONObject("person") ?: continue
                    contacts.add(parsePerson(person))
                }
            }
            if (contacts.isEmpty()) {
                try {
                    val otherUrl = "https://people.googleapis.com/v1/otherContacts:search"
                        .toHttpUrl()
                        .newBuilder()
                        .addQueryParameter("query", query.trim())
                        .addQueryParameter("readMask", "names,emailAddresses,phoneNumbers")
                        .addQueryParameter("pageSize", "15")
                        .build()
                        .toString()
                    val otherJson = JSONObject(executeGet(otherUrl, accessToken))
                    val otherResults = otherJson.optJSONArray("results")
                    if (otherResults != null) {
                        for (i in 0 until otherResults.length()) {
                            val person = otherResults.getJSONObject(i).optJSONObject("person") ?: continue
                            contacts.add(parsePerson(person))
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "otherContacts fallback failed: ${e.message}")
                }
            }
        } else {
            val listUrl = "https://people.googleapis.com/v1/people/me/connections"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("personFields", "names,emailAddresses,phoneNumbers,organizations,photos")
                .addQueryParameter("sortOrder", "FIRST_NAME_ASCENDING")
                .addQueryParameter("pageSize", "50")
                .build()
                .toString()
            val listJson = JSONObject(executeGet(listUrl, accessToken))
            val connections = listJson.optJSONArray("connections")
            if (connections != null) {
                for (i in 0 until connections.length()) {
                    contacts.add(parsePerson(connections.getJSONObject(i)))
                }
            }
        }
        contacts.distinctBy { "${it.displayName}|${it.email}|${it.phone}" }
    }

    private fun parsePerson(person: JSONObject): ContactItem {
        val resourceName = person.optString("resourceName")
        val name = person.optJSONArray("names")?.optJSONObject(0)?.optString("displayName")
        val email = person.optJSONArray("emailAddresses")?.optJSONObject(0)?.optString("value")
        val phone = person.optJSONArray("phoneNumbers")?.optJSONObject(0)?.optString("value")
        val org = person.optJSONArray("organizations")?.optJSONObject(0)?.optString("name")
        val photo = person.optJSONArray("photos")?.optJSONObject(0)?.optString("url")
        return ContactItem(
            resourceName = resourceName,
            displayName = name?.takeIf { it.isNotBlank() } ?: email ?: phone ?: "Nomsiz kontakt",
            email = email?.takeIf { it.isNotBlank() },
            phone = phone?.takeIf { it.isNotBlank() },
            organization = org?.takeIf { it.isNotBlank() },
            photoUrl = photo?.takeIf { it.isNotBlank() },
        )
    }
}
