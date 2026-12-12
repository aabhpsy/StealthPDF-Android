package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class FilesTest {

    @Test fun copyLimitedCopiesWithinLimit() {
        val data = ByteArray(200_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(data.size.toLong(), copyLimited(ByteArrayInputStream(data), out, data.size.toLong()))
        assertEquals(data.toList(), out.toByteArray().toList())
    }

    @Test fun copyLimitedStopsPastLimit() {
        val out = ByteArrayOutputStream()
        try {
            copyLimited(ByteArrayInputStream(ByteArray(200_001)), out, 200_000)
            fail("expected TooLargeException")
        } catch (e: TooLargeException) {
            // Never writes more than the limit.
            assert(out.size() <= 200_000)
        }
    }

    @Test fun cleanNameStripsUnsafeCharacters() {
        assertEquals("a b c", FileNames.clean("a/b\\c.pdf"))
        assertEquals("Document", FileNames.clean(".."))
        assertEquals("Document", FileNames.clean("   "))
        assertEquals("x y", FileNames.clean("x\u0000\ny"))
        assertEquals(80, FileNames.clean("n".repeat(200)).length)
    }

    @Test fun childOfOnlyAllowsDirectChildren() {
        val dir = Files.createTempDirectory("share").toFile()
        try {
            assertNotNull(FileNames.childOf(dir, "Report.pdf"))
            assertNull(FileNames.childOf(dir, "../secret.pdf"))
            assertNull(FileNames.childOf(dir, "sub/x.pdf"))
            assertNull(FileNames.childOf(dir, ".."))
            assertNull(FileNames.childOf(dir, ""))
        } finally {
            dir.deleteRecursively()
        }
    }
}
