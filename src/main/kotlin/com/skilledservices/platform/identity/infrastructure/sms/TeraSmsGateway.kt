package com.skilledservices.platform.identity.infrastructure.sms

import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import com.skilledservices.platform.identity.domain.PhoneOtpGatewayUnavailableException
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

@ConfigurationProperties("platform.sms.tera")
data class TeraSmsProperties(
    val baseUrl: String = "https://sms.tera.et",
    val apiKey: String = "",
    val deviceId: String = "",
)

data class TeraSmsRequest(
    val deviceId: String,
    val recipients: List<String>,
    val message: String,
)

@Configuration
@EnableConfigurationProperties(TeraSmsProperties::class)
class TeraSmsConfiguration {
}

@Component
@ConditionalOnProperty(prefix = "platform.sms", name = ["provider"], havingValue = "tera", matchIfMissing = true)
class TeraSmsGateway(
    builder: RestClient.Builder,
    private val properties: TeraSmsProperties,
) : PhoneOtpDeliveryPort {
    private val client = builder.baseUrl(properties.baseUrl).build()

    override fun send(phone: String, code: String) =
        sendText(phone, "Your Lenny verification code is $code. It expires in 5 minutes. Do not share this code.")

    override fun sendPasswordCode(phone: String, code: String) =
        sendText(phone, "Your Lenny password code is $code. It expires in 5 minutes. Do not share this code.")

    private fun sendText(phone: String, message: String) {
        if (properties.apiKey.isBlank() || properties.deviceId.isBlank()) throw PhoneOtpGatewayUnavailableException()
        try {
            client.post()
                .uri("/api/v1/gateway/send-sms")
                .header("x-api-key", properties.apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    TeraSmsRequest(
                        deviceId = properties.deviceId,
                        recipients = listOf(phone),
                        message = message,
                    ),
                )
                .retrieve()
                .toBodilessEntity()
        } catch (exception: RestClientException) {
            throw PhoneOtpGatewayUnavailableException()
        }
    }
}
