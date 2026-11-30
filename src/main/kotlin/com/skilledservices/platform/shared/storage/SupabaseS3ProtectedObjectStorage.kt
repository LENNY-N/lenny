package com.skilledservices.platform.shared.storage

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.net.URI
import java.nio.file.FileAlreadyExistsException
import java.time.Duration

@ConfigurationProperties("platform.protected-storage.s3")
data class SupabaseS3Properties(
    val endpoint: String = "",
    val region: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    val bucket: String = "",
) {
    fun validated(): SupabaseS3Properties {
        val endpointUri = runCatching { URI.create(endpoint) }
            .getOrElse { throw IllegalArgumentException("SUPABASE_S3_ENDPOINT must be a valid HTTPS URI", it) }
        require(endpointUri.scheme == "https" && endpointUri.host != null && endpointUri.userInfo == null && endpointUri.query == null) {
            "SUPABASE_S3_ENDPOINT must be an HTTPS URI without credentials or query parameters"
        }
        require(region.isNotBlank()) { "SUPABASE_S3_REGION is required when supabase-s3 storage is selected" }
        require(accessKey.isNotBlank()) { "SUPABASE_S3_ACCESS_KEY is required when supabase-s3 storage is selected" }
        require(secretKey.isNotBlank()) { "SUPABASE_S3_SECRET_KEY is required when supabase-s3 storage is selected" }
        require(bucket.matches(Regex("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"))) {
            "SUPABASE_STORAGE_BUCKET must be a valid private bucket name"
        }
        return this
    }
}

@Configuration
@ConditionalOnProperty(
    prefix = "platform.protected-storage",
    name = ["backend"],
    havingValue = "supabase-s3",
)
class SupabaseS3StorageConfiguration {
    @Bean(destroyMethod = "close")
    fun supabaseS3Client(properties: SupabaseS3Properties): S3Client {
        val validated = properties.validated()
        return S3Client.builder()
            .endpointOverride(URI.create(validated.endpoint))
            .region(software.amazon.awssdk.regions.Region.of(validated.region))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(validated.accessKey, validated.secretKey),
                ),
            )
            .forcePathStyle(true)
            .httpClientBuilder(
                UrlConnectionHttpClient.builder()
                    .connectionTimeout(Duration.ofSeconds(10))
                    .socketTimeout(Duration.ofSeconds(30)),
            )
            .build()
    }

    @Bean
    fun supabaseS3ProtectedObjectStorage(
        client: S3Client,
        properties: SupabaseS3Properties,
    ): ProtectedObjectStorage = SupabaseS3ProtectedObjectStorage(client, properties.validated().bucket)
}

class SupabaseS3ProtectedObjectStorage(
    private val client: S3Client,
    private val bucket: String,
) : ProtectedObjectStorage {
    override fun put(storageKey: String, content: ByteArray, contentType: String) {
        val key = validatedProtectedStorageKey(storageKey)
        ensureAbsent(key)
        try {
            client.putObject(
                PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(contentType)
                    .ifNoneMatch("*")
                    .build(),
                RequestBody.fromBytes(content),
            )
        } catch (_: S3Exception) {
            // A failed retry can follow a PUT whose outcome the caller never received.
            throw ProtectedObjectWriteOutcomeUnknownException()
        } catch (_: SdkClientException) {
            throw ProtectedObjectWriteOutcomeUnknownException()
        }
    }

    override fun get(storageKey: String): ByteArray {
        val key = validatedProtectedStorageKey(storageKey)
        try {
            val response: ResponseBytes<GetObjectResponse> = client.getObjectAsBytes(
                GetObjectRequest.builder().bucket(bucket).key(key).build(),
            )
            return response.asByteArray()
        } catch (exception: S3Exception) {
            throw ProtectedStorageUnavailableException()
        } catch (exception: SdkClientException) {
            throw ProtectedStorageUnavailableException()
        }
    }

    override fun delete(storageKey: String) {
        val key = validatedProtectedStorageKey(storageKey)
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build())
        } catch (exception: S3Exception) {
            throw ProtectedStorageUnavailableException()
        } catch (exception: SdkClientException) {
            throw ProtectedStorageUnavailableException()
        }
    }

    private fun ensureAbsent(key: String) {
        try {
            client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
        } catch (exception: S3Exception) {
            if (exception.statusCode() == 404 && exception.awsErrorDetails()?.errorCode() != "NoSuchBucket") return
            throw ProtectedStorageUnavailableException()
        } catch (exception: SdkClientException) {
            throw ProtectedStorageUnavailableException()
        }
        throw FileAlreadyExistsException(key)
    }
}
