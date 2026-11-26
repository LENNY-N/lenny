package com.skilledservices.platform.requests

import com.skilledservices.platform.requests.infrastructure.payment.CbeReceiptClient
import com.skilledservices.platform.requests.infrastructure.payment.PostingFeeProperties
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlin.test.*

class CbeReceiptClientTest {
    private val client = CbeReceiptClient(PostingFeeProperties(
        cbeReceiverAccount = "1234567890123", cbeReceiverName = "Lenny  Test Receiver",
    ))

    @Test
    fun `downloads the bank receipt using receiver suffix and parses only transferred amount`() {
        val connection = response(200, receiptPdf())
        val receipt = assertNotNull(client.fetch("FTTEST123456") { uri ->
            assertEquals("https", uri.scheme)
            assertEquals("apps.cbe.com.et", uri.host)
            assertEquals(100, uri.port)
            assertEquals("id=FTTEST12345667890123", uri.query)
            connection
        })
        assertEquals("FTTEST123456", receipt.reference)
        assertEquals("14567", receipt.payerAccount)
        assertEquals("10123", receipt.receiverAccount)
        assertEquals("150.00".toBigDecimal(), receipt.amount)
        assertEquals("ETB", receipt.currency)
        assertEquals(Instant.parse("2026-05-13T07:04:00Z"), receipt.transferredAt)
        assertTrue(client.matchesReceiver(receipt))
        assertFalse(client.matchesReceiver(receipt.copy(receiverName = "Other Recipient")))
        assertFalse(client.matchesReceiver(receipt.copy(receiverAccount = "1000000000123")))
        Mockito.verify(connection).setInstanceFollowRedirects(false)
        Mockito.verify(connection).disconnect()
    }

    @Test
    fun `temporary HTTP errors and unusable receipts cannot become verified`() {
        listOf(302, 404, 429, 502).forEach { status ->
            assertNull(client.fetch("FTTEST123456") { response(status) })
        }
        val timeout = response(200)
        Mockito.`when`(timeout.inputStream).thenThrow(SocketTimeoutException())
        assertNull(client.fetch("FTTEST123456") { timeout })
        assertNull(client.fetch("FTTEST123456") { response(200, "<html>Error</html>".toByteArray()) })
        assertNull(client.fetch("FTTEST123456") { response(200, receiptPdf(date = "5/35/2026, 10:04:00 AM")) })
        assertNull(client.fetch("FTTEST123456") { response(200, receiptPdf(transferLabel = "Service Charge")) })
        assertFailsWith<IllegalArgumentException> {
            client.fetch("FTTEST123456&other=anything") { error("Unexpected connection") }
        }
    }

    private fun response(status: Int, body: ByteArray = byteArrayOf()): HttpsURLConnection =
        Mockito.mock(HttpsURLConnection::class.java).also {
            Mockito.`when`(it.responseCode).thenReturn(status)
            Mockito.`when`(it.inputStream).thenReturn(body.inputStream())
        }

    private fun receiptPdf(
        date: String = "5/13/2026, 10:04:00 AM",
        transferLabel: String = "Transferred Amount",
    ): ByteArray {
        val rows = listOf(
            "Commercial Bank of Ethiopia" to "",
            "VAT Receipt No" to "FTTEST123456",
            "Payment / Transaction Information" to "",
            "Payer" to "Test Payer",
            "Account" to "1****4567",
            "Receiver" to "Lenny Test Receiver",
            "Account" to "1****0123",
            "Payment Date & Time" to date,
            "Reference No. (VAT Invoice No)" to "FTTEST123456",
            transferLabel to "150.00 ETB",
            "Total amount debited from customers account" to "152.10 ETB",
        )
        return PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { canvas ->
                val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                rows.forEachIndexed { index, (label, value) ->
                    listOf(40f to label, 365f to value).forEach { (x, text) ->
                        canvas.beginText()
                        canvas.setFont(font, 11f)
                        canvas.newLineAtOffset(x, 730f - 23f * index)
                        canvas.showText(text)
                        canvas.endText()
                    }
                }
            }
            ByteArrayOutputStream().also(document::save).toByteArray()
        }
    }
}
