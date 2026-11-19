package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryUnavailableException
import com.skilledservices.platform.identity.infrastructure.email.EmailVerificationProperties
import com.skilledservices.platform.identity.infrastructure.email.SmtpEmailVerificationDelivery
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SmtpEmailVerificationDeliveryTest {
    @Test
    fun `delivery builds a verification link through the configured public backend URL`() {
        val sender = mock(JavaMailSender::class.java)
        val delivery = SmtpEmailVerificationDelivery(
            sender,
            EmailVerificationProperties(
                from = "verify@lenny.example",
                verificationUrl = "https://api.lenny.example/api/v1/auth/email/verify",
            ),
        )

        delivery.sendVerificationEmail("customer@example.test", "challenge.secret_-")

        val message = ArgumentCaptor.forClass(SimpleMailMessage::class.java)
        verify(sender).send(message.capture())
        assertEquals("verify@lenny.example", message.value.from)
        assertEquals(listOf("customer@example.test"), message.value.to?.toList())
        assertEquals("Verify your Lenny email", message.value.subject)
        val link = requireNotNull(message.value.text).lineSequence().first { it.startsWith("https://") }
        val uri = URI(link)
        assertEquals("https://api.lenny.example/api/v1/auth/email/verify", "${uri.scheme}://${uri.authority}${uri.path}")
        assertEquals("token=challenge.secret_-", uri.rawQuery)
    }

    @Test
    fun `delivery fails closed when sender configuration is absent`() {
        val delivery = SmtpEmailVerificationDelivery(
            mock(JavaMailSender::class.java),
            EmailVerificationProperties(from = "", verificationUrl = ""),
        )

        assertFailsWith<EmailVerificationDeliveryUnavailableException> {
            delivery.sendVerificationEmail("customer@example.test", "must-not-be-sent")
        }
    }
}
