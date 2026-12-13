package com.carlink.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.Date
import java.util.zip.GZIPInputStream

class LogUploadTest {
    @Test fun `the file name is safe in a URL and names the build`() {
        val name = LogUpload.fileName(Date(0), "1.0.18", "afce164 /x")
        assertTrue(name, Regex("""\d{4}-\d\d-\d\d_\d{6}_1\.0\.18_afce164x\.txt\.gz""").matches(name))
        assertTrue(Regex("""\d{4}-\d\d-\d\d_\d{6}_1\.0\.18\.txt\.gz""").matches(LogUpload.fileName(Date(0), "1.0.18", "")))
    }

    @Test fun `the base64 length matches the encoder`() {
        for (n in 0..50) assertEquals(Base64.getEncoder().encode(ByteArray(n)).size.toLong(), LogUpload.base64Length(n.toLong()))
    }

    @Test fun `pack makes a gzip of the log and nothing of a missing one`() {
        val dir = kotlin.io.path.createTempDirectory("logupload").toFile()
        val log = File(dir, "log.txt").apply { writeText("first\nsecond\n") }
        val gz = File(dir, "out.gz")
        assertEquals(13L, LogUpload.pack(log, gz))
        assertEquals("first\nsecond\n", GZIPInputStream(gz.inputStream()).use { it.readBytes().decodeToString() })
        assertEquals(0L, LogUpload.pack(File(dir, "missing.txt"), gz))
        dir.deleteRecursively()
    }
}
