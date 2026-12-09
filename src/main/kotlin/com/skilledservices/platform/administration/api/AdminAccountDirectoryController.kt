package com.skilledservices.platform.administration.api

import com.skilledservices.platform.administration.application.AdministrationReportingService
import com.skilledservices.platform.administration.application.AdminAccountDirectoryService
import com.skilledservices.platform.administration.application.AdminAccountDeletionService
import org.springframework.http.HttpStatus
import com.skilledservices.platform.administration.application.AdminVerificationType
import com.skilledservices.platform.administration.application.AdminVerificationStatus
import com.skilledservices.platform.identity.application.AccountAdministrationService
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import org.springframework.validation.annotation.Validated
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = "bearerAuth")
class AdminAccountDirectoryController(
    private val directory: AdminAccountDirectoryService,
    private val deletion: AdminAccountDeletionService,
) {
    @GetMapping("/accounts")
    fun listAccounts(@AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @Size(max = 200) search: String?,
        @RequestParam(required = false) role: AccountRole?,
        @RequestParam(required = false) status: AccountStatus?,
        @RequestParam(required = false) verificationType: AdminVerificationType?,
        @RequestParam(required = false) verificationStatus: AdminVerificationStatus?,
        @RequestParam(defaultValue = "0") @Min(0) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) size: Int) =
        directory.list(UUID.fromString(jwt.subject), search, role, status, verificationType, verificationStatus, page, size)

    @GetMapping("/accounts/{accountId}")
    fun account(@AuthenticationPrincipal jwt: Jwt, @PathVariable accountId: UUID) =
        directory.detail(UUID.fromString(jwt.subject), accountId)

    @DeleteMapping("/accounts/{accountId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@AuthenticationPrincipal jwt: Jwt, @PathVariable accountId: UUID) {
        deletion.delete(UUID.fromString(jwt.subject), accountId)
    }

}
