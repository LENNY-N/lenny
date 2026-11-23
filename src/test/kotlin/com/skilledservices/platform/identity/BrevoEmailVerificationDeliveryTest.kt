package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryUnavailableException
import com.skilledservices.platform.identity.infrastructure.email.BrevoEmailProperties
import com.skilledservices.platform.identity.infrastructure.email.BrevoEmailVerificationDelivery
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import java.security.SecureRandom
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BrevoEmailVerificationDeliveryTest {
    private val endpoint = "https://api.brevo.com/v3/smtp/email"
    private val builder = RestClient.builder().baseUrl("https://api.brevo.com")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val delivery = BrevoEmailVerificationDelivery(
        builder.build(),
        BrevoEmailProperties("test-key", "sender@example.test", "Lenny Test"),
    )
    private val code = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')

    @Test
    fun sendsCodeThroughBrevoTransactionalApi() {
        server.expect(requestTo(endpoint))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("api-key", "test-key"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.sender.email").value("sender@example.test"))
            .andExpect(jsonPath("$.sender.name").value("Lenny Test"))
            .andExpect(jsonPath("$.to[0].email").value("recipient@example.test"))
            .andExpect(jsonPath("$.textContent").value(org.hamcrest.Matchers.containsString("$code. It expires in 5 minutes")))
            .andRespond(withStatus(HttpStatus.CREATED).body("""{"messageId":"test-message"}""").contentType(MediaType.APPLICATION_JSON))

        delivery.sendVerificationEmail("recipient@example.test", code)
        server.verify()
    }

    @Test
    fun sanitizesBrevoRejections() {
        server.expect(requestTo(endpoint))
            .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("Provider payload must not be exposed"))
        val error = assertFailsWith<EmailVerificationDeliveryUnavailableException> {
            delivery.sendVerificationEmail("recipient@example.test", code)
        }
        assertNull(error.cause)
        server.verify()
    }

    @Test
    fun requiresProviderAcknowledgement() {
        server.expect(requestTo(endpoint))
            .andRespond(withStatus(HttpStatus.CREATED).body("{}").contentType(MediaType.APPLICATION_JSON))
        assertFailsWith<EmailVerificationDeliveryUnavailableException> {
            delivery.sendVerificationEmail("recipient@example.test", code)
        }
        server.verify()
    }

    @Test
    fun missingCredentialsFailBeforeNetworkRequest() {
        assertFailsWith<EmailVerificationDeliveryUnavailableException> {
            BrevoEmailVerificationDelivery(builder.build(), BrevoEmailProperties())
                .sendVerificationEmail("recipient@example.test", code)
        }
        server.verify()
    }
}
