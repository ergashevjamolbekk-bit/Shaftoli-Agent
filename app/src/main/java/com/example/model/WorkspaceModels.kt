package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import org.json.JSONArray
import org.json.JSONObject

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val photoUrl: String? = null,
    val preferredCity: String = "Tashkent",
    val preferredLanguage: String = "uz",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val role: String = "user",
    val content: String = "",
    val toolSummary: String? = null,
    val attachmentTitle: String? = null,
    val attachedFilesJson: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun parsedAttachedFiles(): List<DriveFileItem> =
        DriveFileJsonCodec.decodeList(attachedFilesJson)
}

@Keep
@IgnoreExtraProperties
data class WorkspaceNote(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val summary: String = "",
    val sourceType: String = "topic",
    val sourceRef: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class GmailMessageItem(
    val id: String,
    val threadId: String,
    val subject: String,
    val from: String,
    val date: String,
    val snippet: String,
    val body: String,
    val messageIdHeader: String? = null,
)

data class DriveFileItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedTime: String,
    val webViewLink: String?,
    val thumbnailLink: String?,
    val parents: List<String> = emptyList(),
    val shortcutTargetId: String? = null,
    val shortcutTargetMimeType: String? = null,
) {
    val isShortcutFolder: Boolean
        get() = mimeType == "application/vnd.google-apps.shortcut" &&
            shortcutTargetMimeType == "application/vnd.google-apps.folder" &&
            !shortcutTargetId.isNullOrBlank()
    val isFolder: Boolean
        get() = mimeType == "application/vnd.google-apps.folder" || isShortcutFolder
    val effectiveId: String get() = shortcutTargetId?.takeIf { it.isNotBlank() } ?: id
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isPdf: Boolean get() = mimeType == "application/pdf"
    val isGoogleDoc: Boolean get() = mimeType.startsWith("application/vnd.google-apps.")
    val isTextLike: Boolean
        get() = mimeType.startsWith("text/") ||
            mimeType == "application/json" ||
            mimeType == "application/xml"
}

object DriveFileJsonCodec {
    private const val MAX_JSON_CHARS = 6000

    fun encodeList(files: List<DriveFileItem>): String? {
        if (files.isEmpty()) return null
        val capped = files.take(15)
        val includeThumbs = capped.size <= 6
        val arr = JSONArray()
        for (file in capped) {
            val obj = JSONObject().apply {
                put("id", file.id)
                put("name", file.name.take(160))
                put("mimeType", file.mimeType.take(140))
                put("sizeBytes", file.sizeBytes)
                put("modifiedTime", file.modifiedTime.take(64))
                if (includeThumbs && !file.thumbnailLink.isNullOrBlank() && file.thumbnailLink.length <= 350) {
                    put("thumbnailLink", file.thumbnailLink)
                }
            }
            arr.put(obj)
            if (arr.toString().length > MAX_JSON_CHARS) {
                arr.remove(arr.length() - 1)
                break
            }
        }
        return if (arr.length() > 0) arr.toString().take(MAX_JSON_CHARS) else null
    }

    fun decodeList(json: String?): List<DriveFileItem> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isBlank() || name.isBlank()) continue
                    add(
                        DriveFileItem(
                            id = id,
                            name = name,
                            mimeType = obj.optString("mimeType", "application/octet-stream"),
                            sizeBytes = obj.optLong("sizeBytes", 0L),
                            modifiedTime = obj.optString("modifiedTime", ""),
                            webViewLink = null,
                            thumbnailLink = obj.optString("thumbnailLink").takeIf { it.isNotBlank() },
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

data class CalendarEventItem(
    val id: String,
    val summary: String,
    val description: String?,
    val location: String?,
    val startDisplay: String,
    val endDisplay: String,
    val allDay: Boolean,
)

data class ContactItem(
    val resourceName: String,
    val displayName: String,
    val email: String?,
    val phone: String?,
    val organization: String?,
    val photoUrl: String?,
)

data class DailyForecastItem(
    val date: String,
    val minTempC: Double,
    val maxTempC: Double,
    val weatherCode: Int,
    val conditionText: String,
)

data class WeatherInfo(
    val cityName: String,
    val country: String?,
    val temperatureC: Double,
    val feelsLikeC: Double,
    val humidityPercent: Int,
    val windKmh: Double,
    val weatherCode: Int,
    val conditionText: String,
    val dailyForecast: List<DailyForecastItem>,
)
