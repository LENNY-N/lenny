package com.skilledservices.platform.shared.storage

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import org.apache.pdfbox.pdmodel.interactive.action.PDActionLaunch
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import kotlin.test.*

class ProtectedPdfInspectorTest {
    @Test
    fun `real ordinary PDFs remain supported and malformed or disguised files fail closed`() {
        val real = pdf()
        assertTrue(ProtectedFileContentInspector.matches("application/pdf", real))
        for (bad in listOf("%PDF-1.4\n%%EOF".encodeToByteArray(),"<html>%PDF-1.4 %%EOF</html>".encodeToByteArray(), real.copyOf(real.size - 12)))
            assertFalse(ProtectedFileContentInspector.matches("application/pdf", bad))
        assertFalse(ProtectedFileContentInspector.matches("image/svg+xml", "<svg onload='bad()'/>".encodeToByteArray()))
        assertFalse(ProtectedFileContentInspector.matches("text/html", "<script>bad()</script>".encodeToByteArray()))
    }
    @Test
    fun `PDF open actions cannot execute scripts or launch applications`() {
        val javascript = pdf { it.documentCatalog.openAction = PDActionJavaScript("app.alert('unsafe')") }
        val launch = pdf { it.documentCatalog.openAction = PDActionLaunch() }
        assertFalse(ProtectedPdfInspector.isValid(javascript)); assertFalse(ProtectedPdfInspector.isValid(launch))
    }
    private fun pdf(change: (PDDocument)->Unit = {}): ByteArray = PDDocument().use { document ->
        document.addPage(PDPage()); change(document)
        ByteArrayOutputStream().also(document::save).toByteArray()
    }
}
