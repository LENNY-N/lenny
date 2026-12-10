package com.skilledservices.platform.shared.storage

import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.io.ScratchFile
import org.apache.pdfbox.pdfparser.PDFParser
import java.util.Collections
import java.util.IdentityHashMap

/** Parse actual documents, using bounded decompression storage; never accept PDF-looking text. */
object ProtectedPdfInspector {
    fun isValid(content: ByteArray): Boolean {
        if (!content.take(5).toByteArray().contentEquals("%PDF-".encodeToByteArray())) return false
        val tail = content.decodeToString(startIndex = (content.size - 1024).coerceAtLeast(0))
        if (!tail.trimEnd().endsWith("%%EOF")) return false
        return try {
            RandomAccessReadBuffer(content).use { source ->
                ScratchFile.getMainMemoryOnlyInstance(16L * 1024 * 1024).use { cache ->
                    PDFParser(source, "", null, null) { cache }.parse(false).use { document ->
                        !document.isEncrypted && document.numberOfPages > 0 && passiveDocument(document.documentCatalog.cosObject)
                    }
                }
            }
        } catch (_: Exception) { false }
    }

    private fun passiveDocument(root: COSBase): Boolean {
        val seen = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
        fun inspect(value: COSBase?, depth: Int): Boolean {
            if (value == null || !seen.add(value)) return true
            if (depth > 100 || seen.size > 50_000) return false
            return when (value) {
                is COSObject -> inspect(value.`object`, depth + 1)
                is COSDictionary -> {
                    val action = value.getNameAsString(COSName.S)
                    !value.containsKey(COSName.JS) && !value.containsKey(COSName.JAVA_SCRIPT) &&
                        !value.containsKey(COSName.EMBEDDED_FILES) &&
                        value.getNameAsString(COSName.TYPE) != "EmbeddedFile" &&
                        action !in setOf("JavaScript", "Launch", "SubmitForm", "ImportData", "GoToE") &&
                        value.values.all { inspect(it, depth + 1) }
                }
                is COSArray -> value.all { inspect(it, depth + 1) }
                else -> true
            }
        }
        return inspect(root, 0)
    }
}
