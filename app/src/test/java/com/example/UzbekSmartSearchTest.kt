package com.example

import com.example.core.DriveFileActions
import com.example.core.UzbekSmartSearch
import com.example.model.DriveFileItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UzbekSmartSearchTest {

    private fun fakeDriveFile(id: String, name: String) = DriveFileItem(
        id = id,
        name = name,
        mimeType = "application/pdf",
        sizeBytes = 1024L,
        modifiedTime = "2026-12-05T10:00:00Z",
        webViewLink = null,
        thumbnailLink = null,
    )

    @Test
    fun findsUnderscoreHyphenAndCyrillicVariantsForTopicQuery() {
        val candidates = listOf(
            fakeDriveFile("other1", "Budjet_2026.xlsx"),
            fakeDriveFile("f1", "3_mavzu.pdf"),
            fakeDriveFile("f2", "3-mavzu Fizika.docx"),
            fakeDriveFile("f3", "3 мавзу.pptx"),
            fakeDriveFile("f4", "Учинчи_мавзу_konspekt.pdf"),
            fakeDriveFile("other2", "Rasm_tashkent.jpg"),
        )

        val ranked = UzbekSmartSearch.rankFilesHeuristically("3 mavzu", candidates)
        val matchedIds = ranked.map { it.id }.toSet()

        assertTrue("Expected 3_mavzu.pdf to match", "f1" in matchedIds)
        assertTrue("Expected 3-mavzu Fizika.docx to match", "f2" in matchedIds)
        assertTrue("Expected 3 мавзу.pptx to match", "f3" in matchedIds)
        assertTrue("Expected Учинчи_мавзу_konspekt.pdf to match", "f4" in matchedIds)
        assertTrue("Unrelated files should be excluded", "other1" !in matchedIds && "other2" !in matchedIds)
    }

    @Test
    fun expandsDriveApiTermsToIncludeCyrillicAndNumbers() {
        val terms = UzbekSmartSearch.expandDriveApiTerms("3 mavzu top")
        assertTrue(terms.contains("3"))
        assertTrue(terms.contains("mavzu"))
        assertTrue(terms.contains("мавзу"))
    }

    @Test
    fun findsFolderWhenQueryAsksForPapka() {
        val folder = DriveFileItem(
            id = "folder_3",
            name = "3_mavzu_materiallari",
            mimeType = "application/vnd.google-apps.folder",
            sizeBytes = 0L,
            modifiedTime = "2026-12-05T10:00:00Z",
            webViewLink = null,
            thumbnailLink = null,
        )
        val unrelated = fakeDriveFile("other", "Hisobot_2025.pdf")

        val ranked = UzbekSmartSearch.rankFilesHeuristically("3 mavzu papkasini top", listOf(unrelated, folder))
        assertEquals(listOf("folder_3"), ranked.map { it.id })
        assertTrue(folder.isFolder)
    }

    @Test
    fun sanitizeFileNameAppendsMissingExtensionFromMime() {
        assertEquals("Hisobot.pdf", DriveFileActions.sanitizeFileName("Hisobot", "application/pdf"))
        assertEquals("3_mavzu.zip", DriveFileActions.sanitizeFileName("3_mavzu", "application/zip"))
        assertEquals("3_mavzu.docx", DriveFileActions.sanitizeFileName("3_mavzu.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
    }

    @Test
    fun matchesSubjectFolderAndFolderContentsIntentWithUzbekTypos() {
        val econFolder = DriveFileItem(
            id = "folder_econ",
            name = "Iqtisodiyot nazariyasi",
            mimeType = "application/vnd.google-apps.folder",
            sizeBytes = 0L,
            modifiedTime = "2026-12-05T10:00:00Z",
            webViewLink = null,
            thumbnailLink = null,
        )
        val mathFolder = DriveFileItem(
            id = "folder_math",
            name = "Matematika",
            mimeType = "application/vnd.google-apps.folder",
            sizeBytes = 0L,
            modifiedTime = "2026-12-05T10:00:00Z",
            webViewLink = null,
            thumbnailLink = null,
        )

        val allFolders = listOf(mathFolder, econFolder)

        val splitContents = UzbekSmartSearch.matchBestFolderAndRemainingTopic(
            "iqtisodiyot nazaryasi papakasi ichdagi fayllarni yubir",
            allFolders,
        )
        assertEquals("folder_econ", splitContents?.folder?.id)
        assertTrue(splitContents?.wantsAllContents == true)
        assertTrue(UzbekSmartSearch.hasExplicitFolderContentsIntent("iqtisodiyot nazaryasi papakasi ichdagi fayllarni yubir"))

        val splitTopic = UzbekSmartSearch.matchBestFolderAndRemainingTopic(
            "iqtisodiyot nazariyasi fanidan 3-mavzuni topib ber",
            allFolders,
        )
        assertEquals("folder_econ", splitTopic?.folder?.id)
        assertTrue(splitTopic?.wantsAllContents == false)

        val folderChildren = listOf(
            fakeDriveFile("t1", "1-mavzu.pdf"),
            fakeDriveFile("t3", "3-mavzu.pdf"),
        )
        val rankedTopics = UzbekSmartSearch.rankFilesHeuristically(splitTopic!!.remainingTopicQuery, folderChildren)
        assertEquals("t3", rankedTopics.firstOrNull()?.id)
    }
}
