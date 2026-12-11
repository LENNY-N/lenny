package com.skilledservices.platform.profiles.domain

internal const val MAX_VERIFICATION_EVIDENCE_FILES = 10
internal const val MAX_VERIFICATION_EVIDENCE_BYTES = 5L * 1024 * 1024
internal const val VERIFICATION_IDENTIFIER_PATTERN = "^[A-Za-z0-9_-]{1,100}$"

private const val IDENTITY_FRONT = "identity-front"
private const val IDENTITY_BACK = "identity-back"
private const val SELFIE = "selfie"

internal data class VerificationEvidenceDescriptor(val identifier: String, val type: String)

internal enum class VerificationIdentityDocument(val wireName: String, val requiresBack: Boolean) {
    GOVERNMENT_ID("Government ID", true),
    KEBELE_ID("Kebele ID Card", true),
    PASSPORT("Valid Passport", false),
    DRIVERS_LICENSE("Renewed Driver's License", true),
}

internal object VerificationEvidencePolicy {
    private val identifierPattern = Regex(VERIFICATION_IDENTIFIER_PATTERN)
    private val identityIdentifiers = setOf(IDENTITY_FRONT, IDENTITY_BACK, SELFIE)
    private val providerTypes = setOf("CV", "QUALIFICATION", "CERTIFICATE", "WORK_PHOTO", "PORTFOLIO", "REFERENCE", "OTHER")
    private val imageTypes = setOf("image/jpeg", "image/png")

    fun validateProviderDocuments(evidence: List<VerificationEvidenceDescriptor>) {
        if (evidence.size !in 1..MAX_VERIFICATION_EVIDENCE_FILES ||
            evidence.any { !identifierPattern.matches(it.identifier) || it.identifier in identityIdentifiers || it.type !in setOf("CV", "CERTIFICATE", "QUALIFICATION") } ||
            evidence.map { it.identifier }.distinct().size != evidence.size) {
            invalid("Send 1 to 10 CV, CERTIFICATE, or QUALIFICATION files with unique non-identity identifiers")
        }
    }

    fun validate(subject: MarketplaceSubjectType, evidence: List<VerificationEvidenceDescriptor>) {
        if (evidence.size !in 1..MAX_VERIFICATION_EVIDENCE_FILES) {
            invalid("Between 1 and $MAX_VERIFICATION_EVIDENCE_FILES evidence files are allowed")
        }
        if (evidence.any { !identifierPattern.matches(it.identifier) }) {
            invalid("Evidence identifiers may contain only letters, numbers, underscores, and hyphens")
        }
        val byIdentifier = evidence.associateBy { it.identifier }
        if (byIdentifier.size != evidence.size) invalid("Evidence identifiers must be unique")

        val front = byIdentifier[IDENTITY_FRONT] ?: invalid("identity-front is required")
        val document = VerificationIdentityDocument.entries.firstOrNull { it.wireName == front.type }
            ?: invalid("Unsupported identity document type")
        val selfie = byIdentifier[SELFIE] ?: invalid("selfie is required")
        if (selfie.type != "SELFIE") invalid("The selfie item must have type SELFIE")
        val back = byIdentifier[IDENTITY_BACK]
        if (back != null && back.type != front.type) invalid("Identity front and back must have the same document type")
        if (document.requiresBack && back == null) invalid("identity-back is required for this document type")
        if (!document.requiresBack && back != null) invalid("identity-back is not allowed for this document type")

        evidence.filterNot { it.identifier in identityIdentifiers }.forEach {
            if (it.type !in providerTypes) invalid("Unsupported supporting evidence type")
            if (subject != MarketplaceSubjectType.PROVIDER) invalid("Supporting evidence is only allowed for providers")
        }
    }

    fun allowsContentType(identifier: String, contentType: String): Boolean =
        contentType in imageTypes || (identifier !in identityIdentifiers && contentType == "application/pdf")

    private fun invalid(message: String): Nothing = throw InvalidVerificationEvidenceException(message)
}
