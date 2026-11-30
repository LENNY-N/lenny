package com.skilledservices.platform.identity.infrastructure.email

import com.skilledservices.platform.identity.application.EmailVerificationDeliveryRequested
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryPort
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryUnavailableException
import com.skilledservices.platform.identity.domain.PasswordOtpEmailDelivery
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.net.http.HttpClient
import java.time.Duration

@ConfigurationProperties("platform.email-verification.brevo")
class BrevoEmailProperties(
    val apiKey: String = "",
    val fromEmail: String = "",
    val fromName: String = "Lenny",
)

@Configuration
@EnableAsync
@EnableConfigurationProperties(BrevoEmailProperties::class)
class EmailVerificationConfiguration {
    @Bean
    fun emailVerificationResendExecutor() = ThreadPoolTaskExecutor().apply {
        corePoolSize = 2
        maxPoolSize = 4
        queueCapacity = 32
        setThreadNamePrefix("email-verification-resend-")
    }

    @Bean
    fun brevoEmailRestClient(builder: RestClient.Builder): RestClient = builder
        .baseUrl("https://api.brevo.com")
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
            ).apply { setReadTimeout(Duration.ofSeconds(5)) },
        )
        .build()
}

@Component
class BrevoEmailVerificationDelivery(
    @param:Qualifier("brevoEmailRestClient") private val client: RestClient,
    private val properties: BrevoEmailProperties,
) : EmailVerificationDeliveryPort, PasswordOtpEmailDelivery {
    override fun sendVerificationEmail(email: String, code: String) =
        sendCode(email, "Verify your Lenny email", "verification", code)

    override fun sendPasswordCode(email: String, code: String) =
        sendCode(email, "Your Lenny password code", "password", code)

    private fun sendCode(email: String, subject: String, purpose: String, code: String) {
        if (properties.apiKey.isBlank() || properties.fromEmail.isBlank()) {
            throw EmailVerificationDeliveryUnavailableException()
        }
        try {
            val response = client.post()
                .uri("/v3/smtp/email")
                .header("api-key", properties.apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(
                    BrevoEmailRequest(
                        sender = mapOf("email" to properties.fromEmail, "name" to properties.fromName),
                        to = listOf(mapOf("email" to email)),
                        subject = subject,
                        textContent = "Your Lenny $purpose code is $code. It expires in 5 minutes. If you did not request this, ignore this email.",
                    ),
                )
                .retrieve()
                .toEntity(BrevoEmailResponse::class.java)
            if (response.statusCode != HttpStatus.CREATED || response.body?.messageId.isNullOrBlank()) {
                throw EmailVerificationDeliveryUnavailableException()
            }
        } catch (_: RestClientException) {
            throw EmailVerificationDeliveryUnavailableException()
        }
    }

    private class BrevoEmailRequest(
        val sender: Map<String, String>,
        val to: List<Map<String, String>>,
        val subject: String,
        val textContent: String,
    )

    private data class BrevoEmailResponse(val messageId: String? = null)
}

@Component
class EmailVerificationDeliveryListener(
    private val delivery: EmailVerificationDeliveryPort,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun deliver(event: EmailVerificationDeliveryRequested) {
        runCatching { delivery.sendVerificationEmail(event.email, event.code) }
            .onFailure { logger.warn("Email verification delivery failed for challenge {}", event.challengeId) }
    }
}
