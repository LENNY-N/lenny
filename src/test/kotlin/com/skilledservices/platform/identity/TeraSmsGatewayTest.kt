package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.domain.PhoneOtpGatewayUnavailableException
import com.skilledservices.platform.identity.infrastructure.sms.TeraSmsGateway
import com.skilledservices.platform.identity.infrastructure.sms.TeraSmsProperties
import org.junit.jupiter.api.Test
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

class TeraSmsGatewayTest {
    @Test
    fun `submits exactly one recipient using the API key without interpreting queue acceptance as verification`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val gateway = TeraSmsGateway(
            builder,
            TeraSmsProperties("https://sms.example.test", "rotated-test-key", "device-123"),
        )
        server.expect(requestTo("https://sms.example.test/api/v1/gateway/send-sms"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("x-api-key", "rotated-test-key"))
            .andExpect(
                content().json(
                    """{"deviceId":"device-123","recipients":["+251911234567"],"message":"Your Lenny verification code is 123456. It expires in 5 minutes. Do not share this code."}""",
                    true,
                ),
            )
            .andRespond(withSuccess("""{"status":"queued"}""", MediaType.APPLICATION_JSON))

        gateway.send("+251911234567", "123456")
        server.verify()
    }

    @Test
    fun `maps gateway rejection and missing configuration to a safe unavailable error`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val gateway = TeraSmsGateway(builder, TeraSmsProperties("https://sms.example.test", "test-key", "device-123"))
        server.expect(requestTo("https://sms.example.test/api/v1/gateway/send-sms"))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertFailsWith<PhoneOtpGatewayUnavailableException> { gateway.send("+251911234567", "123456") }
        server.verify()
        assertFailsWith<PhoneOtpGatewayUnavailableException> {
            TeraSmsGateway(RestClient.builder(), TeraSmsProperties()).send("+251911234567", "123456")
        }
    }
}
