package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import com.skilledservices.platform.identity.domain.PhoneOtpGatewayUnavailableException
import com.skilledservices.platform.identity.infrastructure.sms.SmsEthiopiaGateway
import com.skilledservices.platform.identity.infrastructure.sms.SmsEthiopiaProperties
import com.skilledservices.platform.identity.infrastructure.sms.TeraSmsGateway
import com.skilledservices.platform.identity.infrastructure.sms.TeraSmsProperties
import com.skilledservices.platform.identity.infrastructure.sms.normalizeEthiopianMsisdn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import kotlin.test.assertFailsWith

class SmsEthiopiaGatewayTest {
    @Test
    fun `submits one normalized Ethiopian recipient with the provider key`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val gateway = SmsEthiopiaGateway(builder, SmsEthiopiaProperties("rotated-test-key"))
        server.expect(requestTo("https://smsethiopia.com/api/sms/send"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("KEY", "rotated-test-key"))
            .andExpect(
                content().json(
                    """{"msisdn":"251911234567","text":"Your Lenny verification code is 123456. It expires in 5 minutes. Do not share this code."}""",
                    true,
                ),
            )
            .andRespond(withSuccess("""{"status":"submitted"}""", MediaType.APPLICATION_JSON))

        gateway.send("+251911234567", "123456")
        server.verify()
    }

    @Test
    fun `normalizes supported Ethiopian phone representations`() {
        assertThat(normalizeEthiopianMsisdn("+251911234567")).isEqualTo("251911234567")
        assertThat(normalizeEthiopianMsisdn("251911234567")).isEqualTo("251911234567")
        assertThat(normalizeEthiopianMsisdn("0911234567")).isEqualTo("251911234567")
        assertThat(normalizeEthiopianMsisdn("911234567")).isEqualTo("251911234567")
        assertThat(normalizeEthiopianMsisdn("+251 911 234 567")).isEqualTo("251911234567")
        assertFailsWith<PhoneOtpGatewayUnavailableException> { normalizeEthiopianMsisdn("+254711234567") }
    }

    @Test
    fun `maps provider rejection invalid phone and missing configuration to safe unavailable error`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val gateway = SmsEthiopiaGateway(builder, SmsEthiopiaProperties("test-key"))
        server.expect(requestTo("https://smsethiopia.com/api/sms/send"))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertFailsWith<PhoneOtpGatewayUnavailableException> { gateway.send("+251911234567", "123456") }
        server.verify()
        assertFailsWith<PhoneOtpGatewayUnavailableException> {
            SmsEthiopiaGateway(RestClient.builder(), SmsEthiopiaProperties()).send("+251911234567", "123456")
        }
        assertFailsWith<PhoneOtpGatewayUnavailableException> { gateway.send("+254711234567", "123456") }
    }

    @Test
    fun `provider property selects exactly one SMS adapter`() {
        ApplicationContextRunner()
            .withBean(RestClient.Builder::class.java, { RestClient.builder() })
            .withUserConfiguration(SmsGatewayTestConfiguration::class.java)
            .withPropertyValues(
                "platform.sms.provider=smsethiopia",
                "platform.sms.smsethiopia.api-key=test-key",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context.getBeansOfType(PhoneOtpDeliveryPort::class.java)).hasSize(1)
                assertThat(context.getBean(PhoneOtpDeliveryPort::class.java)).isInstanceOf(SmsEthiopiaGateway::class.java)
            }

        ApplicationContextRunner()
            .withBean(RestClient.Builder::class.java, { RestClient.builder() })
            .withUserConfiguration(SmsGatewayTestConfiguration::class.java)
            .withPropertyValues(
                "platform.sms.provider=tera",
                "platform.sms.tera.api-key=test-key",
                "platform.sms.tera.device-id=test-device",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context.getBeansOfType(PhoneOtpDeliveryPort::class.java)).hasSize(1)
                assertThat(context.getBean(PhoneOtpDeliveryPort::class.java)).isInstanceOf(TeraSmsGateway::class.java)
            }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TeraSmsProperties::class, SmsEthiopiaProperties::class)
    @Import(TeraSmsGateway::class, SmsEthiopiaGateway::class)
    class SmsGatewayTestConfiguration
}
