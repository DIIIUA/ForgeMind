package com.forgemind.app

import com.forgemind.app.bridge.WorkspaceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafExportPathResolutionTests {

    @Test
    fun resolvesPrimaryExternalStorageDocumentId() {
        val path = WorkspaceManager.resolveExternalStoragePathFromSafDocumentId(
            authority = "com.android.externalstorage.documents",
            documentId = "primary:Download/forgemind_chat.md",
            externalStorageRoot = "/storage/emulated/0"
        )
        assertEquals("/storage/emulated/0/Download/forgemind_chat.md", path)
    }

    @Test
    fun resolvesHomeDocumentsExternalStorageDocumentId() {
        val path = WorkspaceManager.resolveExternalStoragePathFromSafDocumentId(
            authority = "com.android.externalstorage.documents",
            documentId = "home:exports/chat.md",
            externalStorageRoot = "/storage/emulated/0"
        )
        assertEquals("/storage/emulated/0/Documents/exports/chat.md", path)
    }

    @Test
    fun resolvesSdCardVolumeDocumentId() {
        val path = WorkspaceManager.resolveExternalStoragePathFromSafDocumentId(
            authority = "com.android.externalstorage.documents",
            documentId = "1A2B-3C4D:Backups/forgemind.zip",
            externalStorageRoot = "/storage/emulated/0"
        )
        assertEquals("/storage/1A2B-3C4D/Backups/forgemind.zip", path)
    }

    @Test
    fun resolvesDownloadsRawDocumentId() {
        val path = WorkspaceManager.resolveExternalStoragePathFromSafDocumentId(
            authority = "com.android.providers.downloads.documents",
            documentId = "raw:/storage/emulated/0/Download/forgemind_chat.md"
        )
        assertEquals("/storage/emulated/0/Download/forgemind_chat.md", path)
    }

    @Test
    fun extractsMediaStoreIdsForDownloadsAndMediaDocuments() {
        assertEquals(
            123456L,
            WorkspaceManager.extractMediaStoreIdFromSafDocumentId(
                authority = "com.android.providers.downloads.documents",
                documentId = "msf:123456"
            )
        )
        assertEquals(
            98765L,
            WorkspaceManager.extractMediaStoreIdFromSafDocumentId(
                authority = "com.android.providers.downloads.documents",
                documentId = "98765"
            )
        )
        assertEquals(
            42L,
            WorkspaceManager.extractMediaStoreIdFromSafDocumentId(
                authority = "com.android.providers.media.documents",
                documentId = "document:42"
            )
        )
        assertNull(
            WorkspaceManager.extractMediaStoreIdFromSafDocumentId(
                authority = "com.android.externalstorage.documents",
                documentId = "primary:Download/file.md"
            )
        )
    }
}
