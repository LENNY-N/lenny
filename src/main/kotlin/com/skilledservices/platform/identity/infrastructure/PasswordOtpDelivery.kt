package com.skilledservices.platform.identity.infrastructure

import com.skilledservices.platform.identity.application.PasswordOtpDeliveryRequested
import com.skilledservices.platform.identity.domain.PasswordOtpChannel
import com.skilledservices.platform.identity.domain.PasswordOtpEmailDelivery
import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener

@Configuration
class PasswordOtpDeliveryConfiguration {
    @Bean
    fun passwordOtpExecutor() = ThreadPoolTaskExecutor().apply {
        corePoolSize = 2
        maxPoolSize = 4
        queueCapacity = 32
        setThreadNamePrefix("password-otp-")
    }
}

@Component
class PasswordOtpDelivery(
    private val email: PasswordOtpEmailDelivery,
    private val sms: PhoneOtpDeliveryPort,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener
    fun deliver(event: PasswordOtpDeliveryRequested) {
        runCatching {
            when (event.contact.channel) {
                PasswordOtpChannel.EMAIL -> email.sendPasswordCode(event.contact.address, event.code)
                PasswordOtpChannel.PHONE -> sms.sendPasswordCode(event.contact.address, event.code)
            }
        }.onFailure { logger.warn("Password code delivery failed for challenge {}", event.challengeId) }
    }
}
