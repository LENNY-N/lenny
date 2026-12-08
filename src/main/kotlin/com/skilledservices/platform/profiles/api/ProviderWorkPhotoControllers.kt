package com.skilledservices.platform.profiles.api

import com.skilledservices.platform.marketplace.application.ProviderDiscoveryService
import com.skilledservices.platform.profiles.application.ProfilePhotoUpload
import com.skilledservices.platform.profiles.application.ProviderWorkService
import com.skilledservices.platform.profiles.application.WORK_PHOTO_PATH
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.util.UUID

@RestController
class ProviderWorkUploadController(private val work: ProviderWorkService) {
    @PostMapping("/api/v1/providers/me/previous-work", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @PreAuthorize("hasRole('SERVICE_PROVIDER')")
    @SecurityRequirement(name = "bearerAuth")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a Previous Work entry with an uploaded JPEG or PNG photo")
    fun add(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestPart("title") title: String,
        @RequestPart("description") description: String,
        @RequestPart("file") file: MultipartFile,
    ): ProviderWorkSample =
        work.add(jwt.accountId(), title, description, ProfilePhotoUpload(file.contentType.orEmpty(), file.bytes))
}

@RestController
class ProviderWorkPhotoController(
    private val work: ProviderWorkService,
    private val discovery: ProviderDiscoveryService,
) {
    @GetMapping(WORK_PHOTO_PATH)
    @Operation(summary = "Download an attached Previous Work photo for a discoverable provider, its owner, or an administrator")
    fun download(
        @AuthenticationPrincipal jwt: Jwt?,
        @PathVariable providerId: UUID,
        @PathVariable photoId: UUID,
    ): ResponseEntity<ByteArray> {
        val roles = jwt?.getClaimAsStringList("roles").orEmpty()
        val ownerPreview = jwt != null && jwt.accountId() == providerId && "SERVICE_PROVIDER" in roles
        if (!ownerPreview && "ADMIN" !in roles) discovery.get(providerId, jwt?.accountId())
        return profilePhotoResponse(work.download(providerId, photoId), publicCache = false)
    }
}
