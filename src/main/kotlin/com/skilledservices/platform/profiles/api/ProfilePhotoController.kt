package com.skilledservices.platform.profiles.api

import com.skilledservices.platform.profiles.application.ProfilePhotoDownload
import com.skilledservices.platform.profiles.application.ProfilePhotoService
import com.skilledservices.platform.profiles.application.ProfilePhotoUpload
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

data class ProfilePhotoResponse(val profilePhotoUrl: String)

@RestController
@RequestMapping("/api/v1/me/profile-photo")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Profile photo")
class ProfilePhotoController(private val service: ProfilePhotoService) {
    @PutMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Operation(summary = "Upload or replace the authenticated user's profile photo")
    fun replace(
        @AuthenticationPrincipal jwt: Jwt,
        @Parameter(description = "JPEG or PNG image", required = true)
        @RequestPart("file") file: MultipartFile,
    ): ProfilePhotoResponse {
        val result = service.replace(
            jwt.accountId(),
            ProfilePhotoUpload(file.contentType ?: "application/octet-stream", file.bytes),
        )
        return ProfilePhotoResponse(result.profilePhotoUrl)
    }

    @GetMapping
    @Operation(summary = "Download the authenticated user's current profile photo")
    fun download(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(name = "v", required = false) version: java.util.UUID?,
    ): ResponseEntity<ByteArray> =
        profilePhotoResponse(service.downloadOwn(jwt.accountId(), version), publicCache = false)

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove the authenticated user's current profile photo")
    fun remove(@AuthenticationPrincipal jwt: Jwt) = service.remove(jwt.accountId())
}

internal fun profilePhotoResponse(download: ProfilePhotoDownload, publicCache: Boolean): ResponseEntity<ByteArray> {
    val cacheControl = if (publicCache) CacheControl.maxAge(java.time.Duration.ofDays(30)).cachePublic()
    else CacheControl.noStore()
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(download.contentType))
        .contentLength(download.content.size.toLong())
        .cacheControl(cacheControl)
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename("profile-photo").build().toString())
        .body(download.content)
}
