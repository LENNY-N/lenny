package com.skilledservices.platform.profiles.application

import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.io.ScratchFile
import org.apache.pdfbox.pdfparser.PDFParser

internal object VerificationPdfInspector {
    private const val CACHE_LIMIT_BYTES = 16L * 1024 * 1024

    fun isValid(content: ByteArray): Boolean {
        val tail = content.decodeToString(startIndex = (content.size - 1024).coerceAtLeast(0))
        if (!tail.trimEnd().endsWith("%%EOF")) return false
        return try {
            RandomAccessReadBuffer(content).use { source ->
                ScratchFile.getMainMemoryOnlyInstance(CACHE_LIMIT_BYTES).use { cache ->
                    PDFParser(source, "", null, null) { cache }.parse(false).use { document ->
                        !document.isEncrypted && document.numberOfPages > 0
                    }
                }
            }
        } catch (_: Exception) {
            false
        }
    }
}
