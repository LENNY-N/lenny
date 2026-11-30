package com.skilledservices.platform.identity.api

import com.skilledservices.platform.identity.application.PasswordOtpContact
import com.skilledservices.platform.identity.application.PasswordOtpService
import com.skilledservices.platform.identity.application.PasswordOtpSession
import com.skilledservices.platform.identity.domain.PasswordOtpBusyException
import com.skilledservices.platform.identity.domain.PasswordOtpChannel
import com.skilledservices.platform.identity.domain.PasswordOtpInputException
import com.skilledservices.platform.identity.domain.PasswordOtpInvalidException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.core.task.TaskRejectedException
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.ResponseStatus
import java.util.UUID

private const val E164 = "^\\+[1-9][0-9]{7,14}$"

class ForgotPasswordRequest(
    @field:Email @field:Size(max = 320) val email: String? = null,
    @field:Pattern(regexp = E164) val phone: String? = null,
)

class ResetPasswordRequest(
    @field:Email @field:Size(max = 320) val email: String? = null,
    @field:Pattern(regexp = E164) val phone: String? = null,
    @field:Pattern(regexp = "[0-9]{6}") val code: String,
    @field:Size(min = 12, max = 72) @field:Schema(format = "password") val newPassword: String,
)

class PasswordChangeCodeRequest(val channel: PasswordOtpChannel)

class ChangePasswordRequest(
    val channel: PasswordOtpChannel,
    @field:Pattern(regexp = "[0-9]{6}") val code: String,
    @field:Size(min = 12, max = 72) @field:Schema(format = "password") val newPassword: String,
)

@RestController
class PasswordOtpController(private val passwords: PasswordOtpService) {
    @PostMapping("/api/v1/auth/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Request a reset code using exactly one verified email or E.164 phone")
    fun forgot(@Valid @RequestBody request: ForgotPasswordRequest) =
        submit { passwords.requestReset(contact(request.email, request.phone)) }

    @PostMapping("/api/v1/auth/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Reset a password with a one-time code and invalidate existing sessions")
    fun reset(@Valid @RequestBody request: ResetPasswordRequest) =
        passwords.reset(contact(request.email, request.phone), request.code, checked(request.newPassword))

    @PostMapping("/api/v1/me/password/otp")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Request a password-change code on the account's verified email or phone")
    fun requestChange(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: PasswordChangeCodeRequest) =
        submit { passwords.requestChange(jwt.session(), request.channel) }

    @PostMapping("/api/v1/me/password/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Change the signed-in user's password with a one-time code")
    fun change(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: ChangePasswordRequest) =
        passwords.change(jwt.session(), request.channel, request.code, checked(request.newPassword))

    private fun contact(email: String?, phone: String?): PasswordOtpContact = when {
        !email.isNullOrBlank() && phone == null -> PasswordOtpContact(PasswordOtpChannel.EMAIL, email.trim().lowercase())
        email == null && phone != null -> PasswordOtpContact(PasswordOtpChannel.PHONE, phone)
        else -> throw PasswordOtpInputException("Provide exactly one email address or phone number")
    }

    private fun checked(password: String): String {
        if (password.isBlank() || password.encodeToByteArray().size > 72) {
            throw PasswordOtpInputException("Password must contain 12 or more characters and fit within 72 UTF-8 bytes")
        }
        return password
    }

    private fun Jwt.session() = PasswordOtpSession(
        UUID.fromString(subject), getClaim<Number>("credentialVersion")?.toInt() ?: throw PasswordOtpInvalidException(),
    )

    private fun submit(request: () -> Unit) {
        try {
            request()
        } catch (_: TaskRejectedException) {
            throw PasswordOtpBusyException()
        }
    }
}
