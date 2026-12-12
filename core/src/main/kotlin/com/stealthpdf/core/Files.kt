package com.stealthpdf.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Thrown when an incoming file is bigger than the app is willing to take in. */
class TooLargeException(val limit: Long) : IOException("File is larger than ${humanSize(limit)}")

/** Caps on what other apps can push in through "Open with" and "Share to StealthPDF". */
object ImportLimits {
    /** Largest single file, PDF or photo. */
    const val MAX_FILE_BYTES = 300L * 1024 * 1024
    /** Largest total for one share or pick. */
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    /** Most items taken from one share or pick. */
    const val MAX_ITEMS = 200
}

/**
 * Copies [input] to [output] and stops with [TooLargeException] once more than [maxBytes]
 * have come through, so a sender can't fill the phone by lying about the size.
 */
fun copyLimited(input: InputStream, output: OutputStream, maxBytes: Long): Long {
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw TooLargeException(maxBytes)
        output.write(buf, 0, n)
    }
    return total
}

object FileNames {
    /** Removes characters that file systems reject and trims the length. */
    fun clean(name: String): String {
        var n = name.trim().removeSuffix(".pdf").removeSuffix(".PDF")
        n = n.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), " ").replace(Regex("\\s+"), " ").trim()
        if (n.isEmpty() || n == "." || n == "..") n = "Document"
        return n.take(80)
    }

    /**
     * The file called [name] directly inside [dir], or null if the name would point anywhere
     * else (a sub-folder, "..", or a link out of the folder).
     */
    fun childOf(dir: File, name: String): File? {
        if (name.isEmpty() || name.contains('/') || name.contains('\\') || name == "." || name == "..") return null
        val d = dir.canonicalFile
        val f = File(d, name).canonicalFile
        return if (f.parentFile == d) f else null
    }
}
