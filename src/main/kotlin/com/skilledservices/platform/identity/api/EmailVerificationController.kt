package com.skilledservices.platform.identity.api

import com.skilledservices.platform.identity.application.EmailVerificationService
import com.skilledservices.platform.identity.domain.EmailVerificationInvalidException
import com.skilledservices.platform.identity.domain.EmailVerificationRateLimitException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.core.task.TaskRejectedException
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class ResendEmailVerificationRequest(
    @field:NotBlank @field:Email @field:Size(max = 320) val email: String,
)

class VerifyEmailRequest(
    @field:Email @field:Size(max = 320) val email: String? = null,
    @field:Pattern(regexp = "[0-9]{6}") val code: String? = null,
    @field:Size(max = 512) val token: String? = null,
)

@RestController
@RequestMapping("/api/v1/auth/email")
@Tag(name = "Email verification")
class EmailVerificationController(private val service: EmailVerificationService) {
    @PostMapping("/verification/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Request a new code; acceptance does not confirm email delivery")
    fun resend(@Valid @RequestBody request: ResendEmailVerificationRequest) {
        try {
            service.resend(request.email)
        } catch (_: TaskRejectedException) {
            throw EmailVerificationRateLimitException()
        }
    }

    @GetMapping("/verify")
    @Operation(summary = "Verify an email from a legacy single-use verification link", deprecated = true)
    fun verifyLink(@RequestParam @Size(max = 512) token: String) = service.verifyLegacyToken(token).toResponse()

    @PostMapping("/verify")
    @Operation(summary = "Verify a six-digit email code")
    fun verify(@Valid @RequestBody request: VerifyEmailRequest): ContactVerificationResponse = when {
        request.email != null && request.code != null && request.token == null ->
            service.verifyCode(request.email, request.code).toResponse()
        request.email == null && request.code == null && request.token != null ->
            service.verifyLegacyToken(request.token).toResponse()
        else -> throw EmailVerificationInvalidException()
    }
}

internal fun com.skilledservices.platform.identity.application.AccountContactSnapshot.toResponse() =
    ContactVerificationResponse(emailVerified, phoneVerified)
