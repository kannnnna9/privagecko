package id.privagecko.browser.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadHandoffTest {

    @Test
    fun extractsFilenameFromContentDispositionOrUrlPath() {
        val fromDisposition = DownloadHandoff.fromResponse(
            uri = "https://example.com/download?id=1",
            contentDisposition = "attachment; filename=\"dokumen rahasia.pdf\"",
            contentType = "application/pdf; charset=utf-8"
        )
        assertEquals(
            DownloadRequest(
                url = "https://example.com/download?id=1",
                filename = "dokumen rahasia.pdf",
                mimeType = "application/pdf"
            ),
            fromDisposition
        )

        val unquoted = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=arsip_2026.zip; size=42",
            contentType = "Application/ZIP"
        )
        assertEquals("arsip_2026.zip", unquoted.filename)
        assertEquals("application/zip", unquoted.mimeType)

        val rfc5987 = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=\"fallback.pdf\"; filename*=UTF-8''laporan%20akhir+v2.pdf",
            contentType = "application/pdf"
        )
        assertEquals("laporan akhir+v2.pdf", rfc5987.filename)

        val fromUrlPath = DownloadHandoff.fromResponse(
            uri = "https://example.com/files/PrivaGecko%20v0.1.0.apk?dl=1",
            contentDisposition = null,
            contentType = "application/vnd.android.package-archive"
        )
        assertEquals("PrivaGecko v0.1.0.apk", fromUrlPath.filename)
        assertEquals("application/vnd.android.package-archive", fromUrlPath.mimeType)

        val extensionlessUrl = DownloadHandoff.fromResponse(
            uri = "https://example.com/download?id=99",
            contentDisposition = null,
            contentType = "application/octet-stream"
        )
        assertEquals("unduhan", extensionlessUrl.filename)

        val rootUrl = DownloadHandoff.fromResponse(
            uri = "https://example.com/",
            contentDisposition = null,
            contentType = null
        )
        assertEquals("unduhan", rootUrl.filename)
        assertNull(rootUrl.mimeType)
    }

    @Test
    fun sanitizesPathTraversalAndSeparatorsAndMimeParameters() {
        val posixTraversal = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=\"../../etc/passwd\"",
            contentType = "text/plain; charset=utf-8"
        )
        assertEquals("passwd", posixTraversal.filename)
        assertFalse(posixTraversal.filename.contains(".."))
        assertFalse(posixTraversal.filename.contains("/"))

        val windowsTraversal = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=\"..\\..\\secret.pdf\"",
            contentType = "application/pdf"
        )
        assertEquals("secret.pdf", windowsTraversal.filename)
        assertFalse(windowsTraversal.filename.contains("\\"))

        val doubledTraversal = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=\"....//....//evil.apk\"",
            contentType = null
        )
        assertEquals("evil.apk", doubledTraversal.filename)

        val onlyTraversal = DownloadHandoff.fromResponse(
            uri = "https://example.com/download",
            contentDisposition = "attachment; filename=\"../..\"",
            contentType = "; charset=utf-8"
        )
        assertEquals("unduhan", onlyTraversal.filename)
        assertNull(onlyTraversal.mimeType)

        val doubleDotInName = DownloadHandoff.fromResponse(
            uri = "https://example.com/dl",
            contentDisposition = "attachment; filename=\"file..name.pdf\"",
            contentType = "   "
        )
        assertFalse(doubleDotInName.filename.contains(".."))
        assertEquals("file.name.pdf", doubleDotInName.filename)
        assertNull(doubleDotInName.mimeType)

        val encodedUrlTraversal = DownloadHandoff.fromResponse(
            uri = "https://example.com/files/..%2F..%2Fbad.zip",
            contentDisposition = null,
            contentType = "application/zip"
        )
        assertEquals("bad.zip", encodedUrlTraversal.filename)
    }
}
