package com.skilledservices.platform

import com.zaxxer.hikari.HikariDataSource
import com.skilledservices.platform.identity.infrastructure.bootstrap.DevAdminBootstrap
import com.skilledservices.platform.requests.domain.PostingFeePaymentGateway
import com.skilledservices.platform.shared.config.CorsProperties
import com.skilledservices.platform.shared.storage.LocalProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.model.ChatModel
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "DB_URL=jdbc:postgresql://localhost/overridden-by-service-connection",
        "DB_USERNAME=test",
        "DB_PASSWORD=test",
        "DB_SSL_MODE=disable",
        "JWT_SECRET_BASE64=U3RhZ2luZ1Byb2ZpbGVUZXN0U2VjcmV0S2V5TXVzdEJlQXRMZWFzdDQ4Qnl0ZXNMb25nISE=",
        "CORS_ALLOWED_ORIGINS=https://one.example,https://two.example",
        "PROTECTED_STORAGE_BACKEND=local",
        "platform.protected-storage.local-root=build/test-protected-storage",
        "SPRING_AI_CHAT_MODEL=none",
        "DEV_ADMIN_ENABLED=false",
    ],
)
@ActiveProfiles("staging")
@Testcontainers
class StagingProfilePostgresIntegrationTest {
    @Autowired
    lateinit var environment: Environment

    @Autowired
    lateinit var dataSource: HikariDataSource

    @Autowired
    lateinit var protectedObjectStorage: ProtectedObjectStorage

    @Autowired
    lateinit var chatModels: ObjectProvider<ChatModel>

    @Autowired
    lateinit var devAdminBootstrap: ObjectProvider<DevAdminBootstrap>

    @Autowired
    lateinit var postingFeePaymentGateway: PostingFeePaymentGateway

    @Autowired
    lateinit var corsProperties: CorsProperties

    @Test
    fun `staging starts safely without AI key or dev admin`() {
        assertTrue(environment.activeProfiles.contains("staging"))
        assertEquals("0.0.0.0", environment.getProperty("server.address"))
        assertEquals("10000", environment.getProperty("server.port"))
        assertEquals(5, dataSource.maximumPoolSize)
        assertEquals(1, dataSource.minimumIdle)
        assertTrue(protectedObjectStorage is LocalProtectedObjectStorage)
        assertNull(chatModels.ifAvailable)
        assertNull(devAdminBootstrap.ifAvailable)
        assertEquals("unavailable", postingFeePaymentGateway.providerIdentifier)
        assertFalse(postingFeePaymentGateway.available)
        assertEquals(listOf("https://one.example", "https://two.example"), corsProperties.allowedOrigins)
    }

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
