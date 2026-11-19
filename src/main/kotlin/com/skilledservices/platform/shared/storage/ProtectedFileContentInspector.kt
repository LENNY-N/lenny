package com.skilledservices.platform.shared.storage

import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

object ProtectedFileContentInspector {
    fun matches(contentTypeValue: String, content: ByteArray): Boolean {
        if (content.isEmpty()) return false
        return when (contentTypeValue.trim().lowercase()) {
            "application/pdf" -> validPdf(content)
            "image/jpeg" -> validImage(content, setOf("jpeg", "jpg"))
            "image/png" -> validImage(content, setOf("png"))
            else -> true
        }
    }

    private fun validPdf(content: ByteArray): Boolean {
        val prefix = content.copyOfRange(0, minOf(content.size, 1024)).toString(Charsets.ISO_8859_1)
        val suffix = content.copyOfRange(maxOf(0, content.size - 2048), content.size).toString(Charsets.ISO_8859_1)
        return prefix.contains("%PDF-") && suffix.contains("%%EOF")
    }

    private fun validImage(content: ByteArray, expectedFormats: Set<String>): Boolean = runCatching {
        ByteArrayInputStream(content).use { bytes ->
            ImageIO.createImageInputStream(bytes).use { imageInput ->
                if (imageInput == null) return@runCatching false
                val readers = ImageIO.getImageReaders(imageInput)
                if (!readers.hasNext()) return@runCatching false
                val reader = readers.next()
                try {
                    reader.input = imageInput
                    if (reader.formatName.lowercase() !in expectedFormats) return@runCatching false
                    val width = reader.getWidth(0)
                    val height = reader.getHeight(0)
                    if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > 25_000_000L) {
                        return@runCatching false
                    }
                    reader.read(0) != null
                } finally {
                    reader.dispose()
                }
            }
        }
    }.getOrDefault(false)
}
