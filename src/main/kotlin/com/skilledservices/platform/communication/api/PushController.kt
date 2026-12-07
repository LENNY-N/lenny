package com.skilledservices.platform.communication.api

import com.skilledservices.platform.communication.application.PushNotifications
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class RegisterPushDeviceRequest(
    val accountId: UUID,
    @field:Pattern(regexp = "[A-Za-z0-9_-]{22}") val installationId: String,
    @field:NotBlank val projectId: String,
)

@RestController
@RequestMapping("/api/v1/me/push/device")
@PreAuthorize("isAuthenticated()")
@SecurityRequirement(name = "bearerAuth")
class PushDeviceController(private val push: PushNotifications) {
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun register(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: RegisterPushDeviceRequest) {
        val accountId = UUID.fromString(jwt.subject)
        if (request.accountId != accountId) throw AccessDeniedException("Push registration account mismatch")
        push.register(accountId, jwt.sessionId(), request.installationId, request.projectId)
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(@AuthenticationPrincipal jwt: Jwt) =
        push.remove(UUID.fromString(jwt.subject), jwt.sessionId())

    private fun Jwt.sessionId() = UUID.fromString(getClaimAsString("sid"))
}

@RestController
@RequestMapping("/api/v1/health/push")
class PushHealthController(private val push: PushNotifications) {
    @GetMapping
    fun health() = mapOf("status" to push.status.name)
}
