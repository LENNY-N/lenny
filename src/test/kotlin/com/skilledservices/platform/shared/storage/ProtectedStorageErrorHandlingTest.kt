package com.skilledservices.platform.shared.storage

import com.skilledservices.platform.shared.web.ApiExceptionHandler
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.PutObjectRequest

class ProtectedStorageErrorHandlingTest {
    @Test
    fun `missing bucket is mapped to a provider-neutral storage exception`() {
        val client = mock(S3Client::class.java)
        val missingBucket = NoSuchBucketException.builder()
            .statusCode(404)
            .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchBucket").errorMessage("provider detail").build())
            .build()
        `when`(client.headObject(org.mockito.ArgumentMatchers.any(HeadObjectRequest::class.java)))
            .thenThrow(missingBucket)
        val storage = SupabaseS3ProtectedObjectStorage(client, "lenny-protected")

        assertThatThrownBy { storage.put("profile-photos/account/object/png", byteArrayOf(1), "image/png") }
            .isInstanceOf(ProtectedStorageUnavailableException::class.java)
            .hasMessage("Protected file storage is temporarily unavailable")
        verify(client, never()).putObject(
            org.mockito.ArgumentMatchers.any(PutObjectRequest::class.java),
            org.mockito.ArgumentMatchers.any(RequestBody::class.java),
        )
    }

    @Test
    fun `HTTP mapping returns controlled 503 without provider details`() {
        val response = ApiExceptionHandler().protectedStorageUnavailable(MockHttpServletRequest())

        assertThat(response.statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        assertThat(response.body?.properties?.get("code")).isEqualTo("PROTECTED_STORAGE_UNAVAILABLE")
        assertThat(response.body?.detail).isEqualTo("Protected file storage is temporarily unavailable")
        assertThat(response.body.toString()).doesNotContain("S3", "Supabase", "bucket", "provider detail")
    }
}
