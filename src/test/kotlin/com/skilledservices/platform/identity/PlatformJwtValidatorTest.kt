package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.infrastructure.security.PlatformJwtValidator
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jwt.Jwt
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformJwtValidatorTest {
    private val validator = PlatformJwtValidator()
    @Test
    fun `valid current platform tokens retain all supported marketplace roles`() {
        for (roles in listOf(listOf("CUSTOMER"),listOf("SERVICE_PROVIDER"),listOf("ADMIN"),listOf("ADMIN","CUSTOMER")))
            assertFalse(validator.validate(token(mapOf("roles" to roles))).hasErrors())
    }
    @Test
    fun `missing expiry identity or typed security claims cannot become valid tokens`() {
        for ((key, value) in listOf("exp" to null, "iat" to null, "sub" to "not-an-id", "sid" to "not-an-id", "credentialVersion" to "1", "credentialVersion" to 1.5, "credentialVersion" to 0, "roles" to "ADMIN", "roles" to emptyList<String>(), "roles" to listOf("UNKNOWN")))
            assertTrue(validator.validate(token(mapOf(key to value))).hasErrors(), key)
    }
    private fun token(overrides: Map<String,Any?>): Jwt {
        val now = Instant.now()
        val claims = mutableMapOf<String,Any>("sub" to UUID.randomUUID().toString(),"sid" to UUID.randomUUID().toString(),"credentialVersion" to 1,"roles" to listOf("CUSTOMER"),"iat" to now,"exp" to now.plusSeconds(900))
        overrides.forEach { (key,value) -> if(value == null) claims.remove(key) else claims[key]=value }
        return Jwt.withTokenValue("test").header("alg","HS256").claims { it.putAll(claims) }.build()
    }
}
