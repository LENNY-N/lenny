package com.skilledservices.platform.profiles

import com.skilledservices.platform.profiles.domain.InvalidVerificationEvidenceException
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType.CUSTOMER
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType.PROVIDER
import com.skilledservices.platform.profiles.domain.VerificationEvidenceDescriptor
import com.skilledservices.platform.profiles.domain.VerificationEvidencePolicy
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerificationEvidencePolicyTest {
    private val government = identity("Government ID", true)
    private val cv = VerificationEvidenceDescriptor("cv", "CV")

    @Test
    fun `accepts supported identity documents and optional provider evidence`() {
        VerificationEvidencePolicy.validate(CUSTOMER, identity("Valid Passport", false))
        for (type in listOf("Government ID", "Kebele ID Card", "Renewed Driver's License")) {
            VerificationEvidencePolicy.validate(PROVIDER, identity(type, true))
            VerificationEvidencePolicy.validate(PROVIDER, identity(type, true) + cv)
            val missingBack = assertFailsWith<InvalidVerificationEvidenceException> {
                VerificationEvidencePolicy.validate(PROVIDER, identity(type, false))
            }
            assertContains(missingBack.message.orEmpty(), "identity-back is required")
        }
    }

    @Test
    fun `rejects missing conflicting duplicate and unsupported classifications`() {
        reject(government.drop(1), "identity-front is required")
        reject(government.dropLast(1), "selfie is required")
        for (item in government + cv) reject(government + cv + item, "unique")
        reject(government.map { if (it.identifier == "selfie") it.copy(type = "Government ID") else it }, "type SELFIE")
        reject(listOf(government.first().copy(type = "Unknown ID")) + government.drop(1), "Unsupported identity")
        reject(government.map { if (it.identifier == "identity-back") it.copy(type = "Kebele ID Card") else it }, "same document")
        reject(identity("Valid Passport", true), "not allowed")
        reject(government + cv.copy(identifier = " cv "), "identifiers may contain")
        reject(government + cv.copy(type = "SELFIE"), "Unsupported supporting")
        assertFailsWith<InvalidVerificationEvidenceException> { VerificationEvidencePolicy.validate(CUSTOMER, government + cv) }
    }

    @Test
    fun `allows PDF exclusively for supporting evidence`() {
        for (item in government) {
            assertTrue(VerificationEvidencePolicy.allowsContentType(item.identifier, "image/png"))
            assertTrue(VerificationEvidencePolicy.allowsContentType(item.identifier, "image/jpeg"))
            assertFalse(VerificationEvidencePolicy.allowsContentType(item.identifier, "application/pdf"))
        }
        assertTrue(VerificationEvidencePolicy.allowsContentType(cv.identifier, "application/pdf"))
    }

    private fun reject(items: List<VerificationEvidenceDescriptor>, message: String) {
        val error = assertFailsWith<InvalidVerificationEvidenceException> {
            VerificationEvidencePolicy.validate(PROVIDER, items)
        }
        assertContains(error.message.orEmpty(), message)
    }

    private fun identity(type: String, includeBack: Boolean) = buildList {
        add(VerificationEvidenceDescriptor("identity-front", type))
        if (includeBack) add(VerificationEvidenceDescriptor("identity-back", type))
        add(VerificationEvidenceDescriptor("selfie", "SELFIE"))
    }
}
