package com.skilledservices.platform.requests.infrastructure.payment

import com.skilledservices.platform.requests.domain.PostingFeePaymentGateway
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

const val CBE_PROVIDER = "cbe"
internal val cbeReferencePattern = Regex("FT[A-Z0-9]{8,30}")
internal val cbeAccountPattern = Regex("[0-9]{13}")

interface CbeReceiptLookup {
    fun fetch(reference: String): CbeReceipt?
    fun matchesReceiver(receipt: CbeReceipt): Boolean
}

data class CbeReceipt(
    val reference: String,
    val payerAccount: String,
    val receiverName: String,
    val receiverAccount: String,
    val amount: BigDecimal,
    val currency: String,
    val transferredAt: Instant,
)

@Component
@ConditionalOnProperty(prefix = "platform.posting-fee", name = ["provider"], havingValue = CBE_PROVIDER)
class CbeReceiptClient(properties: PostingFeeProperties) :
    CbeReceiptLookup, PostingFeePaymentGateway by UnavailablePostingFeePaymentGateway() {
    override val providerIdentifier = CBE_PROVIDER
    override val available = true
    private val account = properties.cbeReceiverAccount.trim().also {
        require(cbeAccountPattern.matches(it)) { "CBE_RECEIVER_ACCOUNT must contain 13 digits" }
    }
    private val receiverName = normalizeName(properties.cbeReceiverName).also {
        require(it.isNotEmpty()) { "CBE_RECEIVER_NAME is required" }
    }

    init {
        require(properties.currency.equals("ETB", ignoreCase = true)) { "CBE posting fees must use ETB" }
    }

    override fun fetch(reference: String): CbeReceipt? =
        fetch(reference) { it.toURL().openConnection() as HttpsURLConnection }

    internal fun fetch(reference: String, connect: (URI) -> HttpsURLConnection): CbeReceipt? {
        require(cbeReferencePattern.matches(reference))
        val uri = URI.create("https://apps.cbe.com.et:100/?id=" + reference + account.takeLast(8))
        val connection = connect(uri)
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "application/pdf")
            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
            if (connection.responseCode != 200 || connection.contentLengthLong > MAX_RECEIPT_BYTES) return null
            val bytes = connection.inputStream.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val count = stream.read(chunk)
                    if (System.nanoTime() > deadline) return null
                    if (count < 0) break
                    if (buffer.size() + count > MAX_RECEIPT_BYTES) return null
                    buffer.write(chunk, 0, count)
                }
                buffer.toByteArray()
            }
            CbeReceiptParser.parse(bytes)
        } catch (_: java.io.IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    override fun matchesReceiver(receipt: CbeReceipt): Boolean {
        val receiptAccount = receipt.receiverAccount
        val expectedAccount = if (cbeAccountPattern.matches(receiptAccount)) account else accountHint(account)
        return normalizeName(receipt.receiverName) == receiverName && receiptAccount == expectedAccount
    }

    private companion object {
        const val MAX_RECEIPT_BYTES = 1024 * 1024
    }
}

internal fun accountHint(account: String) = account.take(1) + account.takeLast(4)

private val spaces = Regex("[\\s\\p{Zs}]+")
private fun normalizeName(value: String) = value.trim().replace(spaces, " ").uppercase(Locale.ROOT)

internal object CbeReceiptParser {
    private val dateFormat = DateTimeFormatter.ofPattern("M/d/uuuu, h:mm:ss a", Locale.US)
        .withResolverStyle(ResolverStyle.STRICT)
    private val bankZone = ZoneId.of("Africa/Addis_Ababa")
    private val referenceValue = Regex("FT[A-Z0-9]{8,30}")
    private val amountValue = Regex("((?:[0-9]{1,9}|[0-9]{1,3}(?:,[0-9]{3}){1,2})\\.[0-9]{2}) (ETB)")
    private val maskedAccount = Regex("([0-9])\\*+([0-9]{4})")

    fun parse(bytes: ByteArray): CbeReceipt? {
        if (!bytes.take(5).toByteArray().contentEquals("%PDF-".toByteArray(Charsets.US_ASCII))) return null
        return try {
            Loader.loadPDF(bytes).use { document ->
                if (document.isEncrypted || document.numberOfPages != 1) return null
                val text = PDFTextStripper().apply { sortByPosition = true }.getText(document)
                parseText(text)
            }
        } catch (_: java.io.IOException) {
            null
        }
    }

    private fun parseText(text: String): CbeReceipt? {
        val lines = text.lineSequence().map { it.trim().replace(spaces, " ") }.filter { it.isNotEmpty() }.toList()
        val heading = lines.indexOf("Payment / Transaction Information")
        if (heading < 0) return null
        val details = lines.drop(heading + 1)
        val payer = details.indexOfFirst { it == "Payer" || it.startsWith("Payer ") }
        val receiver = details.indexOfFirst { it == "Receiver" || it.startsWith("Receiver ") }
        val date = details.indexOfFirst { it.startsWith("Payment Date & Time") }
        if (payer < 0 || receiver <= payer || date <= receiver) return null
        val payerAccount = accountFrom(value(details.subList(payer, receiver), "Account")) ?: return null
        val receiverDetails = details.subList(receiver, date)
        val receiverAccount = accountFrom(value(receiverDetails, "Account")) ?: return null
        val receiverName = value(receiverDetails, "Receiver") ?: return null
        val reference = value(details, "Reference No. (VAT Invoice No)")?.takeIf(referenceValue::matches) ?: return null
        val amount = value(details, "Transferred Amount")?.let(amountValue::matchEntire) ?: return null
        val transferredAt = try {
            LocalDateTime.parse(value(details, "Payment Date & Time") ?: return null, dateFormat)
                .atZone(bankZone).toInstant()
        } catch (_: java.time.format.DateTimeParseException) {
            return null
        }
        return CbeReceipt(reference, payerAccount, receiverName, receiverAccount,
            amount.groupValues[1].replace(",", "").toBigDecimal(), amount.groupValues[2], transferredAt)
    }

    private fun value(lines: List<String>, label: String): String? {
        val matching = lines.indices.filter { lines[it] == label || lines[it].startsWith("$label ") }
        val index = matching.singleOrNull() ?: return null
        return lines[index].removePrefix(label).trim().ifEmpty { lines.getOrNull(index + 1) ?: return null }
    }

    private fun accountFrom(value: String?): String? {
        val account = value ?: return null
        if (cbeAccountPattern.matches(account)) return account
        val masked = maskedAccount.matchEntire(account) ?: return null
        return masked.groupValues[1] + masked.groupValues[2]
    }
}
