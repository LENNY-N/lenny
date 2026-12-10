package com.skilledservices.platform.identity.api
import com.skilledservices.platform.shared.web.securityClientAddress

import com.skilledservices.platform.identity.application.PhoneOtpService
import com.skilledservices.platform.identity.application.PhoneOtpRequested
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID
import jakarta.servlet.http.HttpServletRequest
import com.skilledservices.platform.identity.application.PhoneAuthVerified

data class RequestPhoneOtpRequest(
    @field:Pattern(regexp = "^\\+[1-9][0-9]{7,14}$", message = "must use E.164 format, for example +251911234567")
    @field:Schema(example = "+251911234567")
    val phone: String,
)

data class VerifyPhoneOtpRequest(
    val challengeId: UUID,
    @field:Pattern(regexp = "^[0-9]{6}$", message = "must contain exactly six digits")
    @field:Schema(example = "123456")
    val code: String,
)

data class PhoneOtpRequestedResponse(
    val challengeId: UUID,
    val expiresAt: Instant,
    val resendAvailableAt: Instant,
)

@RestController
@RequestMapping("/api/v1/me/contact-verification/phone")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Contact verification")
class PhoneOtpController(private val service: PhoneOtpService) {
    @PostMapping("/otp")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Submit one phone verification OTP to the authenticated account's current phone")
    fun request(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: RequestPhoneOtpRequest) =
        service.request(UUID.fromString(jwt.subject), request.phone).toResponse()

    @PostMapping("/otp/verify")
    @Operation(summary = "Verify an unexpired, unused phone OTP challenge")
    fun verify(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: VerifyPhoneOtpRequest) =
        service.verify(UUID.fromString(jwt.subject), request.challengeId, request.code).toResponse()
}

private fun PhoneOtpRequested.toResponse() = PhoneOtpRequestedResponse(challengeId, expiresAt, resendAvailableAt)
data class PhoneAuthVerifiedResponse(
    val verificationToken: String,
    val expiresAt: Instant,
)

@RestController
@RequestMapping("/api/v1/auth/phone")
@Tag(name = "Phone authentication")
class PublicPhoneOtpController(private val service: PhoneOtpService) {
    @PostMapping("/otp")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Send a pre-authentication OTP to a phone, whether or not an account exists")
    fun request(
        @Valid @RequestBody request: RequestPhoneOtpRequest,
        servletRequest: HttpServletRequest,
    ) = service.requestAuthentication(
        request.phone,
        servletRequest.securityClientAddress(),
    ).toResponse()

    @PostMapping("/otp/verify")
    @Operation(summary = "Verify a pre-authentication phone OTP and issue a short-lived single-use token")
    fun verify(@Valid @RequestBody request: VerifyPhoneOtpRequest) =
        service.verifyAuthentication(request.challengeId, request.code).toResponse()
}

private fun PhoneAuthVerified.toResponse() = PhoneAuthVerifiedResponse(verificationToken, expiresAt)
