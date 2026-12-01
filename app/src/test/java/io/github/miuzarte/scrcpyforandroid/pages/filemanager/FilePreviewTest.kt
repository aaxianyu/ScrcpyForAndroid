package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import org.junit.Assert.assertEquals
import org.junit.Test

class FilePreviewTest {

    @Test
    fun knownExtensionsMapToTheirMimeType() {
        assertEquals("image/png", FilePreview.mimeTypeFor("screenshot.png"))
        assertEquals("image/jpeg", FilePreview.mimeTypeFor("photo.JPG"))
        assertEquals("text/markdown", FilePreview.mimeTypeFor("README.md"))
        assertEquals("application/pdf", FilePreview.mimeTypeFor("manual.pdf"))
        assertEquals("video/mp4", FilePreview.mimeTypeFor("clip.mp4"))
    }

    @Test
    fun unmappedExtensionFallsBackToBinaryType() {
        assertEquals("application/octet-stream", FilePreview.mimeTypeFor("archive.zip"))
        assertEquals("application/octet-stream", FilePreview.mimeTypeFor("README"))
        assertEquals("application/octet-stream", FilePreview.mimeTypeFor("trailing."))
    }
}
