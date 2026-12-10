package com.skilledservices.platform.shared

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.io.ByteArrayOutputStream

/** Real wire-format fixtures, rather than a PDF header and footer with no document between them. */
fun validPdfDocument(): ByteArray = PDDocument().use { document ->
    document.addPage(PDPage())
    ByteArrayOutputStream().also(document::save).toByteArray()
}
