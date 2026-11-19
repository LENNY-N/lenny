package com.skilledservices.platform.identity.api

import com.skilledservices.platform.identity.application.EmailVerificationService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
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

data class VerifyEmailRequest(
    @field:NotBlank @field:Size(max = 512) val token: String,
)

@RestController
@RequestMapping("/api/v1/auth/email")
@Tag(name = "Email verification")
class EmailVerificationController(private val service: EmailVerificationService) {
    @PostMapping("/verification/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Resend email verification without disclosing unknown email addresses")
    fun resend(@Valid @RequestBody request: ResendEmailVerificationRequest) {
        service.resend(request.email)
    }

    @GetMapping("/verify")
    @Operation(summary = "Verify an email from a single-use verification link")
    fun verifyLink(@RequestParam @Size(max = 512) token: String) = service.verify(token).toResponse()

    @PostMapping("/verify")
    @Operation(summary = "Verify an email token from a mobile client")
    fun verify(@Valid @RequestBody request: VerifyEmailRequest) = service.verify(request.token).toResponse()
}

internal fun com.skilledservices.platform.identity.application.AccountContactSnapshot.toResponse() =
    ContactVerificationResponse(emailVerified, phoneVerified)
