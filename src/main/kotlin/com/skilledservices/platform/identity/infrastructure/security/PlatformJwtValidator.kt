package com.skilledservices.platform.identity.infrastructure.security

import com.skilledservices.platform.identity.domain.AccountRole
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import java.util.UUID

/** Only accept the claim contract issued by this API; malformed claims must produce 401, not 500. */
internal class PlatformJwtValidator : OAuth2TokenValidator<Jwt> {
    override fun validate(token: Jwt): OAuth2TokenValidatorResult {
        val valid = runCatching {
            val roles = token.claims["roles"] as? Collection<*> ?: return@runCatching false
            val version = token.claims["credentialVersion"] as? Number ?: return@runCatching false
            token.expiresAt != null && token.issuedAt != null &&
                token.expiresAt!!.isAfter(token.issuedAt) &&
                uuid(token.claims["sub"]) && uuid(token.claims["sid"]) &&
                version.toLong() in 1..Int.MAX_VALUE && version.toDouble() == version.toLong().toDouble() &&
                roles.isNotEmpty() && roles.all { it is String && it in AccountRole.entries.map(AccountRole::name) }
        }.getOrDefault(false)
        return if (valid) OAuth2TokenValidatorResult.success()
        else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "Platform token claims are invalid", null))
    }
    private fun uuid(value: Any?) = value is String && runCatching { UUID.fromString(value).toString() == value.lowercase() }.getOrDefault(false)
}
