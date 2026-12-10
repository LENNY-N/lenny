package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.IdentityContactService
import com.skilledservices.platform.identity.application.RegistrationCommand
import com.skilledservices.platform.identity.application.LoginCommand
import com.skilledservices.platform.identity.domain.InvalidCredentialsException
import com.skilledservices.platform.identity.application.GoogleIdentityVerifier
import com.skilledservices.platform.identity.application.VerifiedGoogleIdentity
import com.skilledservices.platform.identity.application.PhoneAuthenticationTokenPort
import com.skilledservices.platform.identity.application.EmailVerificationIssuancePort
import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.ContactEmailMismatchException
import com.skilledservices.platform.identity.domain.IssuedAccessToken
import com.skilledservices.platform.identity.domain.InvalidRefreshTokenException
import com.skilledservices.platform.identity.domain.PasswordHashPort
import com.skilledservices.platform.identity.domain.RefreshSession
import com.skilledservices.platform.identity.domain.RefreshSessionStore
import com.skilledservices.platform.identity.domain.SessionPolicy
import com.skilledservices.platform.identity.domain.ExternalIdentity
import com.skilledservices.platform.identity.domain.ExternalIdentityProvider
import com.skilledservices.platform.identity.domain.ExternalIdentityStore
import com.skilledservices.platform.profiles.application.VerificationRegistrationPort
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerification
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class AuthServiceTest {
    private val now = Instant.parse("2026-11-04T10:00:00Z")
    private val accounts = InMemoryAccountStore()
    private val verifications = InMemoryVerificationStore()
    private val sessions = InMemoryRefreshSessionStore()
    private var passwordChecks = 0
    private val service = AuthService(
        accountStore = accounts,
        verificationTrustService = verifications,
        refreshSessionStore = sessions,
        externalIdentityStore = InMemoryExternalIdentityStore(),
        googleIdentityVerifier = GoogleIdentityVerifier { VerifiedGoogleIdentity("unused", "unused@example.test") },
        phoneAuthenticationTokens = PhoneAuthenticationTokenPort { error("Phone authentication is not used in this test") },
        emailVerificationIssuance = NoopEmailVerificationIssuance,
        passwordHashPort = object : PasswordHashPort {
            override fun hash(rawPassword: String) = PrefixPasswordHasher.hash(rawPassword)
            override fun matches(rawPassword: String, encodedPassword: String): Boolean { passwordChecks++; return PrefixPasswordHasher.matches(rawPassword, encodedPassword) }
        },
        accessTokenPort = AccessTokenPort { _, sessionId, issuedAt ->
            IssuedAccessToken("access-$sessionId", issuedAt.plusSeconds(900))
        },
        sessionPolicy = object : SessionPolicy {
            override val refreshTokenTtl: Duration = Duration.ofDays(30)
        },
        clock = Clock.fixed(now, ZoneOffset.UTC),
    )

    @Test
    fun `unknown passwordless and existing accounts each perform a password comparison`() {
        accounts.save(Account(UUID.randomUUID(), "known@example.test", null, PrefixPasswordHasher.hash("valid-password"),
            AccountStatus.ACTIVE, setOf(AccountRole.CUSTOMER), true, false, 1, now, now))
        accounts.save(Account(UUID.randomUUID(), "phone-only@example.test", null, null,
            AccountStatus.ACTIVE, setOf(AccountRole.CUSTOMER), true, false, 1, now, now))
        for (email in listOf("missing@example.test", "phone-only@example.test", "known@example.test"))
            assertFailsWith<InvalidCredentialsException> { service.login(LoginCommand(email,"wrong-password"), ClientContext(null,null)) }
        assertEquals(3, passwordChecks)
        service.login(LoginCommand("known@example.test","valid-password"), ClientContext(null,null))
        assertEquals(4, passwordChecks)
    }

    @Test
    fun `registration separates verification state and refresh tokens are one time`() {
        val registered = service.registerServiceProvider(
            RegistrationCommand(
                email = "  PROVIDER@Example.com ",
                phone = "+251911234567",
                password = "a-secure-password",
            ),
            ClientContext("unit-test", "127.0.0.1"),
        )

        assertEquals("provider@example.com", registered.account.email)
        assertEquals(setOf(AccountRole.SERVICE_PROVIDER), registered.account.roles)
        assertFalse(registered.account.emailVerified)
        assertFalse(registered.account.phoneVerified)
        assertEquals(MarketplaceVerificationStatus.PENDING, registered.verifications.single().status)
        assertNotEquals(registered.refreshToken, sessions.storedSessions.values.single().tokenHash)

        val rotated = service.refresh(registered.refreshToken, ClientContext(null, null))
        assertNotEquals(registered.refreshToken, rotated.refreshToken)
        assertFailsWith<InvalidRefreshTokenException> {
            service.refresh(registered.refreshToken, ClientContext(null, null))
        }
    }

    @Test
    fun `profile contact update cannot change email and resets phone verification`() {
        val account = accounts.save(
            Account(
                id = UUID.randomUUID(),
                email = "customer@example.com",
                phone = "+251911111111",
                passwordHash = "hashed",
                status = AccountStatus.ACTIVE,
                roles = setOf(AccountRole.CUSTOMER),
                emailVerified = true,
                phoneVerified = true,
                credentialVersion = 1,
                createdAt = now.minusSeconds(60),
                updatedAt = now.minusSeconds(60),
            ),
        )
        val contacts = IdentityContactService(accounts, NoopEmailVerificationIssuance, Clock.fixed(now, ZoneOffset.UTC))

        val updated = contacts.updateCustomerContact(account.id, " CUSTOMER@example.com ", "+251922222222")

        assertEquals("customer@example.com", updated.email)
        assertEquals("+251922222222", updated.phone)
        assertFalse(updated.phoneVerified)
        assertFailsWith<ContactEmailMismatchException> {
            contacts.updateCustomerContact(account.id, "attacker@example.com", null)
        }
        assertEquals("customer@example.com", accounts.findById(account.id)?.email)
        assertEquals("+251922222222", accounts.findById(account.id)?.phone)
    }
}

private class InMemoryExternalIdentityStore : ExternalIdentityStore {
    private val values = linkedMapOf<UUID, ExternalIdentity>()
    override fun findByProviderAndSubject(provider: ExternalIdentityProvider, subject: String) = values.values.firstOrNull { it.provider == provider && it.providerSubject == subject }
    override fun findByAccountAndProvider(accountId: UUID, provider: ExternalIdentityProvider) = values.values.firstOrNull { it.accountId == accountId && it.provider == provider }
    override fun save(identity: ExternalIdentity) = identity.also { values[it.id] = it }
}

private class InMemoryAccountStore : AccountStore {
    private val values = linkedMapOf<UUID, Account>()

    override fun existsByEmail(email: String) = values.values.any { it.email == email }
    override fun existsByPhone(phone: String) = values.values.any { it.phone == phone }
    override fun findByEmail(email: String) = values.values.firstOrNull { it.email == email }
    override fun findByPhone(phone: String) = values.values.firstOrNull { it.phone == phone }
    override fun findById(id: UUID) = values[id]
    override fun save(account: Account): Account = account.also { values[it.id] = it }
}

private class InMemoryVerificationStore : VerificationRegistrationPort {
    private val values = linkedMapOf<UUID, MarketplaceVerification>()

    override fun initializePending(
        accountId: UUID,
        subjectType: MarketplaceSubjectType,
        now: Instant,
    ): MarketplaceVerification = MarketplaceVerification(
        id = UUID.randomUUID(),
        accountId = accountId,
        subjectType = subjectType,
        status = MarketplaceVerificationStatus.PENDING,
        submittedAt = null,
        reviewedAt = null,
        reviewerAdminId = null,
        decisionNote = null,
        createdAt = now,
        updatedAt = now,
    ).also { values[it.id] = it }

    override fun findByAccountId(accountId: UUID): List<MarketplaceVerification> =
        values.values.filter { it.accountId == accountId }
}

private class InMemoryRefreshSessionStore : RefreshSessionStore {
    val storedSessions = linkedMapOf<UUID, RefreshSession>()

    override fun save(session: RefreshSession): RefreshSession = session.also { storedSessions[it.id] = it }
    override fun findByIdForUpdate(id: UUID) = storedSessions[id]
    override fun revokeAllForAccount(accountId: UUID, revokedAt: Instant): Int {
        val matching = storedSessions.values.filter { it.accountId == accountId && it.revokedAt == null }
        matching.forEach { storedSessions[it.id] = it.copy(revokedAt = revokedAt) }
        return matching.size
    }
}

private object PrefixPasswordHasher : PasswordHashPort {
    override fun hash(rawPassword: String) = "hashed:$rawPassword"
    override fun matches(rawPassword: String, encodedPassword: String) = encodedPassword == hash(rawPassword)
}

private object NoopEmailVerificationIssuance : EmailVerificationIssuancePort {
    override fun issueForRegistration(account: Account) = Unit
    override fun issueForChangedEmail(accountId: UUID) = Unit
}
