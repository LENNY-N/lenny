package com.skilledservices.platform.shared.storage

import com.skilledservices.platform.requests.domain.PostingFeePaymentGateway
import com.skilledservices.platform.requests.infrastructure.payment.PostingFeePaymentConfiguration
import com.skilledservices.platform.requests.infrastructure.payment.PostingFeeProperties
import com.skilledservices.platform.shared.config.CorsProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class ProtectedStorageConfigurationTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun `local storage remains create-only and rejects unsafe keys`() {
        val storage = LocalProtectedObjectStorage(
            ProtectedStorageProperties(localRoot = tempDirectory.toString()),
        )
        val content = "protected-content".toByteArray()

        storage.put("verification/opaque-id/document-id", content, "application/pdf")

        assertContentEquals(content, storage.get("verification/opaque-id/document-id"))
        assertFailsWith<FileAlreadyExistsException> {
            storage.put("verification/opaque-id/document-id", content, "application/pdf")
        }
        assertFailsWith<IllegalArgumentException> {
            storage.put("verification/../outside", content, "application/pdf")
        }
    }

    @Test
    fun `local backend selects only local storage`() {
        storageContext
            .withPropertyValues(
                "platform.protected-storage.backend=local",
                "platform.protected-storage.local-root=${tempDirectory.toAbsolutePath()}",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context).hasSingleBean(ProtectedObjectStorage::class.java)
                assertThat(context.getBean(ProtectedObjectStorage::class.java))
                    .isInstanceOf(LocalProtectedObjectStorage::class.java)
                assertThat(context).doesNotHaveBean(S3Client::class.java)
            }
    }

    @Test
    fun `supabase backend selects S3 storage with valid configuration`() {
        storageContext
            .withPropertyValues(*validS3Properties)
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context).hasSingleBean(ProtectedObjectStorage::class.java)
                assertThat(context.getBean(ProtectedObjectStorage::class.java))
                    .isInstanceOf(SupabaseS3ProtectedObjectStorage::class.java)
                assertThat(context).hasSingleBean(S3Client::class.java)
            }
    }

    @Test
    fun `supabase backend fails clearly when credentials are absent`() {
        storageContext
            .withPropertyValues(
                "platform.protected-storage.backend=supabase-s3",
                "platform.protected-storage.s3.endpoint=https://project-ref.storage.supabase.co/storage/v1/s3",
                "platform.protected-storage.s3.region=us-east-1",
                "platform.protected-storage.s3.bucket=lenny-protected",
            )
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure)
                    .hasRootCauseMessage("SUPABASE_S3_ACCESS_KEY is required when supabase-s3 storage is selected")
            }
    }

    @Test
    fun `S3 adapter preserves bucket key and create-only request semantics`() {
        val client = mock(S3Client::class.java)
        val missing = S3Exception.builder().statusCode(404).message("not found").build()
        `when`(client.headObject(org.mockito.ArgumentMatchers.any(HeadObjectRequest::class.java)))
            .thenThrow(missing)
        val storage = SupabaseS3ProtectedObjectStorage(client, "lenny-protected")

        storage.put("requests/request-id/object-id", "bytes".toByteArray(), "application/pdf")

        val request = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(client).putObject(request.capture(), org.mockito.ArgumentMatchers.any(RequestBody::class.java))
        assertThat(request.value.bucket()).isEqualTo("lenny-protected")
        assertThat(request.value.key()).isEqualTo("requests/request-id/object-id")
        assertThat(request.value.contentType()).isEqualTo("application/pdf")
        assertThat(request.value.ifNoneMatch()).isEqualTo("*")
        assertThatThrownBy { storage.put("requests/../../secret", byteArrayOf(), "application/pdf") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `comma-separated CORS origins bind as a list`() {
        ApplicationContextRunner()
            .withUserConfiguration(CorsTestConfiguration::class.java)
            .withPropertyValues(
                "platform.cors.allowed-origins=https://one.example,https://two.example",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context.getBean(CorsProperties::class.java).allowedOrigins)
                    .containsExactly("https://one.example", "https://two.example")
            }
    }

    @Test
    fun `production cannot create the local test payment gateway`() {
        assertLocalTestPaymentGatewayIsBlocked("prod")
    }

    @Test
    fun `staging cannot create the local test payment gateway`() {
        assertLocalTestPaymentGatewayIsBlocked("staging")
    }

    private fun assertLocalTestPaymentGatewayIsBlocked(profile: String) {
        ApplicationContextRunner()
            .withInitializer { context ->
                context.environment.setActiveProfiles(profile)
            }
            .withUserConfiguration(PaymentTestConfiguration::class.java)
            .withPropertyValues(
                "platform.posting-fee.provider=local-test",
                "platform.posting-fee.local-test-webhook-secret=not-a-real-secret-value",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context).doesNotHaveBean(PostingFeePaymentGateway::class.java)
            }
    }

    private companion object {
        val storageContext = ApplicationContextRunner()
            .withUserConfiguration(StorageTestConfiguration::class.java)

        val validS3Properties = arrayOf(
            "platform.protected-storage.backend=supabase-s3",
            "platform.protected-storage.s3.endpoint=https://project-ref.storage.supabase.co/storage/v1/s3",
            "platform.protected-storage.s3.region=us-east-1",
            "platform.protected-storage.s3.access-key=test-access-key",
            "platform.protected-storage.s3.secret-key=test-secret-key",
            "platform.protected-storage.s3.bucket=lenny-protected",
        )
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ProtectedStorageProperties::class, SupabaseS3Properties::class)
    @Import(LocalProtectedObjectStorage::class, SupabaseS3StorageConfiguration::class)
    class StorageTestConfiguration

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CorsProperties::class)
    class CorsTestConfiguration

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PostingFeeProperties::class)
    @Import(PostingFeePaymentConfiguration::class)
    class PaymentTestConfiguration
}
