package com.skilledservices.platform.identity.infrastructure.email

import com.skilledservices.platform.identity.application.EmailVerificationDeliveryRequested
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryPort
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.mail.MailException
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.util.UriComponentsBuilder

@ConfigurationProperties("platform.email-verification")
data class EmailVerificationProperties(
    val from: String = "",
    val verificationUrl: String = "http://localhost:8080/api/v1/auth/email/verify",
)

@Component
class SmtpEmailVerificationDelivery(
    private val mailSender: JavaMailSender,
    private val properties: EmailVerificationProperties,
) : EmailVerificationDeliveryPort {
    override fun sendVerificationEmail(email: String, verificationToken: String) {
        if (properties.from.isBlank() || properties.verificationUrl.isBlank()) {
            throw EmailVerificationDeliveryUnavailableException()
        }
        val link = UriComponentsBuilder.fromUriString(properties.verificationUrl)
            .queryParam("token", verificationToken)
            .build()
            .encode()
            .toUriString()
        val message = SimpleMailMessage().apply {
            from = properties.from
            setTo(email)
            subject = "Verify your Lenny email"
            text = "Verify your Lenny email by opening this link within 24 hours:\n\n$link\n\nIf you did not request this, ignore this email."
        }
        try {
            mailSender.send(message)
        } catch (_: MailException) {
            throw EmailVerificationDeliveryUnavailableException()
        }
    }
}

@Component
class EmailVerificationDeliveryListener(
    private val delivery: EmailVerificationDeliveryPort,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun deliver(event: EmailVerificationDeliveryRequested) {
        runCatching { delivery.sendVerificationEmail(event.email, event.rawToken) }
            .onFailure { logger.warn("Email verification delivery failed for challenge {}", event.challengeId) }
    }
}
