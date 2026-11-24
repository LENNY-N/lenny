package com.skilledservices.platform

import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArchitectureBoundaryTest {
    @Test
    fun `marketplace and requests do not depend on verification persistence and controllers do not use repositories`() {
        val root = Path.of("src", "main", "kotlin", "com", "skilledservices", "platform")
        val marketplaceAndRequests = listOf(root.resolve("marketplace"), root.resolve("requests"))
            .flatMap { directory -> Files.walk(directory).use { paths -> paths.filter { it.extension == "kt" }.toList() } }
        val bookingFiles = Files.walk(root.resolve("booking")).use { paths -> paths.filter { it.extension == "kt" }.toList() }
        val communicationFiles = Files.walk(root.resolve("communication")).use { paths -> paths.filter { it.extension == "kt" }.toList() }
        val feedbackFiles = Files.walk(root.resolve("feedback")).use { paths -> paths.filter { it.extension == "kt" }.toList() }
        val administrationFiles = Files.walk(root.resolve("administration")).use { paths -> paths.filter { it.extension == "kt" }.toList() }
        (marketplaceAndRequests + bookingFiles + communicationFiles + feedbackFiles + administrationFiles).forEach { file ->
            val source = Files.readString(file)
            assertFalse(source.contains("profiles.infrastructure.persistence"), "$file must not depend on verification persistence")
            if (file.toString().contains("${java.io.File.separator}api${java.io.File.separator}")) {
                assertFalse(source.contains("JpaRepository"), "$file controller/DTO code must not depend on JPA repositories")
                assertFalse(source.contains("infrastructure.persistence"), "$file controller/DTO code must not depend on persistence")
            }
            if (file.toString().contains("${java.io.File.separator}domain${java.io.File.separator}")) {
                assertFalse(source.contains(".api."), "$file domain code must not depend on API classes")
                assertFalse(source.contains("org.springframework.web"), "$file domain code must not depend on web classes")
            }
        }
        val requestService = Files.readString(root.resolve("requests/application/RequestService.kt"))
        assertTrue(requestService.contains("CustomerEligibilityService"), "Requests must use the customer eligibility boundary")
        assertTrue(requestService.contains("ProviderRequestEligibility"), "Direct invitations must use the shared provider request eligibility check")
        val requestSources = marketplaceAndRequests.filter { it.startsWith(root.resolve("requests")) }
        val providerSdkMarkers = listOf("com.stripe", "chapa", "telebirr", "paypal", "stripe")
        requestSources.filterNot { it.toString().contains("${java.io.File.separator}infrastructure${java.io.File.separator}") }.forEach { file ->
            val source = Files.readString(file).lowercase()
            providerSdkMarkers.forEach { marker -> assertFalse(source.contains(marker), "$file must not import or name a payment-provider SDK") }
        }
        val paymentDomain = Files.readString(root.resolve("requests/domain/PaymentProposalModels.kt"))
        assertTrue(paymentDomain.contains("interface PostingFeePaymentGateway"), "Payment gateway must remain a project-owned port")
        val participation = Files.readString(root.resolve("requests/application/MarketplaceParticipationServices.kt"))
        assertTrue(participation.contains("ProviderEligibilityService"), "Shared provider request eligibility must use the profile eligibility boundary")
        val discovery = Files.readString(root.resolve("marketplace/application/MarketplaceServices.kt"))
        assertTrue(discovery.contains("ProviderBookingAvailabilityQuery"), "Marketplace discovery must use the Booking-owned availability query")
        assertFalse(discovery.contains("booking.infrastructure"), "Marketplace discovery must not access Booking persistence")
        val bookingService = Files.readString(root.resolve("booking/application/BookingServices.kt"))
        assertTrue(bookingService.contains("CustomerEligibilityService") && bookingService.contains("ProviderEligibilityService"), "Booking must use both eligibility boundaries")
        assertFalse(bookingService.contains("verification.infrastructure"), "Booking must not access verification persistence")
        bookingFiles.forEach { file ->
            val source = Files.readString(file)
            listOf(".communication.", ".messaging.", ".notification.", ".support.").forEach { forbidden ->
                assertFalse(source.contains(forbidden), "$file must not leak later communication/support modules into Booking")
            }
        }
        communicationFiles.filterNot { it.toString().contains("${java.io.File.separator}infrastructure${java.io.File.separator}") }.forEach { file ->
            val source = Files.readString(file)
            assertFalse(source.contains("booking.infrastructure") || source.contains("requests.infrastructure") || source.contains("identity.infrastructure"),
                "$file must use explicit application/domain boundaries rather than another module's persistence")
        }
        val communicationService = Files.readString(root.resolve("communication/application/CommunicationServices.kt"))
        assertTrue(communicationService.contains("BookingDisputePort"), "Communication must mutate Booking only through the Booking-owned dispute port")
        assertTrue(communicationService.contains("MarketplaceRelationshipQuery"), "Communication relationship authorization must use an explicit read boundary")
        val requestServiceSource = Files.readString(root.resolve("requests/application/RequestService.kt"))
        assertTrue(requestServiceSource.contains("MarketplaceInteractionPolicy"), "Direct Invitations must enforce the shared blocking policy")
        val feedbackService = Files.readString(root.resolve("feedback/application/FeedbackService.kt"))
        assertTrue(feedbackService.contains("BookingFeedbackQuery"), "Feedback must read Booking eligibility through the Booking-owned query boundary")
        assertFalse(feedbackService.contains("booking.infrastructure"), "Feedback must not access Booking persistence")
        val suggestionService = Files.readString(root.resolve("marketplace/application/CategorySuggestionService.kt"))
        assertTrue(suggestionService.contains("CategorySuggestionPort"), "AI category suggestion must retain a project-owned port")
        assertFalse(suggestionService.contains("org.springframework.ai"), "Marketplace application code must not depend on Spring AI internals")
        val aiAdapter = Files.readString(root.resolve("integration/ai/SpringAiCategorySuggestionAdapter.kt"))
        assertTrue(aiAdapter.contains("org.springframework.ai.chat.model.ChatModel"), "Spring AI integration must remain in the integration adapter")
        val identityApplication = Files.walk(root.resolve("identity/application")).use { paths -> paths.filter { it.extension == "kt" }.toList() }
        identityApplication.forEach { file ->
            val source = Files.readString(file)
            assertFalse(source.contains("com.nimbusds") || source.contains("jose.jwt"), "$file auth application code must not depend on Nimbus internals")
        }
        val googleAdapter = root.resolve("identity/infrastructure/google/GoogleIdentityVerifierAdapter.kt")
        assertTrue(Files.exists(googleAdapter), "Google provider implementation must remain infrastructure-only")
    }
}
