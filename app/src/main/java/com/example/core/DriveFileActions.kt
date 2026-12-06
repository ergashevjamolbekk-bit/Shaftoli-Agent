package com.example.core

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object DriveFileActions {

    fun sanitizeFileName(rawName: String, mimeType: String): String {
        val base = rawName.trim()
            .ifBlank { "drive_fayl" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if ('.' in base && base.substringAfterLast('.').length in 1..6) {
            return base
        }
        val ext = fallbackExtensionForMime(mimeType)
            ?: runCatching { MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) }.getOrNull()
        return if (!ext.isNullOrBlank()) "$base.$ext" else base
    }

    private fun fallbackExtensionForMime(mimeType: String): String? = when (mimeType.lowercase()) {
        "application/pdf" -> "pdf"
        "application/zip" -> "zip"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "text/plain" -> "txt"
        "text/csv" -> "csv"
        else -> null
    }

    suspend fun saveToDeviceDownloads(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = sanitizeFileName(fileName, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ShaftoliAgent")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Yuklamalar papkasiga yozib bo'lmadi.")
                resolver.openOutputStream(itemUri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IllegalStateException("Fayl oqimi ochilmadi.")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                "Yuklandi: Downloads/ShaftoliAgent/$safeName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ShaftoliAgent")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, safeName)
                outFile.writeBytes(bytes)
                "Yuklandi: ${outFile.name}"
            }
        }
    }

    suspend fun prepareShareFileUri(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): Result<Pair<Uri, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = sanitizeFileName(fileName, mimeType)
            val shareDir = File(context.cacheDir, "shared_files")
            if (!shareDir.exists()) shareDir.mkdirs()

            // Remove stale cached files older than 2 hours
            val cutoff = System.currentTimeMillis() - 2 * 60 * 60 * 1000L
            shareDir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) f.delete()
            }

            val outFile = File(shareDir, safeName)
            outFile.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile,
            )
            uri to safeName
        }
    }

    fun launchActualFileShare(
        context: Context,
        fileUri: Uri,
        mimeType: String,
        fileName: String,
    ) {
        val resolvedMime = mimeType.ifBlank { "*/*" }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, fileUri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TITLE, fileName)
            clipData = ClipData.newRawUri(fileName, fileUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Faylni ulashish: $fileName").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    }
}
