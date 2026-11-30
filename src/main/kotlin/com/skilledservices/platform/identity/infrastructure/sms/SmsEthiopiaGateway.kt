package com.skilledservices.platform.identity.infrastructure.sms

import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import com.skilledservices.platform.identity.domain.PhoneOtpGatewayUnavailableException
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

@ConfigurationProperties("platform.sms.smsethiopia")
data class SmsEthiopiaProperties(
    val apiKey: String = "",
)

data class SmsEthiopiaRequest(
    val msisdn: String,
    val text: String,
)

@Configuration
@EnableConfigurationProperties(SmsEthiopiaProperties::class)
class SmsEthiopiaConfiguration

@Component
@ConditionalOnProperty(prefix = "platform.sms", name = ["provider"], havingValue = "smsethiopia")
class SmsEthiopiaGateway(
    builder: RestClient.Builder,
    private val properties: SmsEthiopiaProperties,
) : PhoneOtpDeliveryPort {
    private val client = builder.baseUrl("https://smsethiopia.com").build()

    override fun send(phone: String, code: String) =
        sendText(phone, "Your Lenny verification code is $code. It expires in 5 minutes. Do not share this code.")

    override fun sendPasswordCode(phone: String, code: String) =
        sendText(phone, "Your Lenny password code is $code. It expires in 5 minutes. Do not share this code.")

    private fun sendText(phone: String, text: String) {
        if (properties.apiKey.isBlank()) throw PhoneOtpGatewayUnavailableException()
        val msisdn = normalizeEthiopianMsisdn(phone)
        try {
            client.post()
                .uri("/api/sms/send")
                .header("KEY", properties.apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    SmsEthiopiaRequest(
                        msisdn = msisdn,
                        text = text,
                    ),
                )
                .retrieve()
                .toBodilessEntity()
        } catch (exception: RestClientException) {
            throw PhoneOtpGatewayUnavailableException()
        }
    }
}

internal fun normalizeEthiopianMsisdn(value: String): String {
    val compact = value.trim().replace(Regex("[\\s()-]"), "")
    val normalized = when {
        compact.matches(Regex("\\+2519[0-9]{8}")) -> compact.drop(1)
        compact.matches(Regex("2519[0-9]{8}")) -> compact
        compact.matches(Regex("09[0-9]{8}")) -> "251${compact.drop(1)}"
        compact.matches(Regex("9[0-9]{8}")) -> "251$compact"
        else -> throw PhoneOtpGatewayUnavailableException()
    }
    return normalized
}
