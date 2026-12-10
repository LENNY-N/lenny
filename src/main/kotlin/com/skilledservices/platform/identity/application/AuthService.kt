package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.DuplicateContactException
import com.skilledservices.platform.identity.domain.InactiveAccountException
import com.skilledservices.platform.identity.domain.InvalidCredentialsException
import com.skilledservices.platform.identity.domain.InvalidRefreshTokenException
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.PasswordHashPort
import com.skilledservices.platform.identity.domain.PasswordPolicy
import com.skilledservices.platform.identity.domain.MarketplaceModeContactReadOnlyException
import com.skilledservices.platform.identity.domain.RefreshSession
import com.skilledservices.platform.identity.domain.RefreshSessionStore
import com.skilledservices.platform.identity.domain.SessionPolicy
import com.skilledservices.platform.identity.domain.ExternalIdentity
import com.skilledservices.platform.identity.domain.ExternalIdentityProvider
import com.skilledservices.platform.identity.domain.ExternalIdentityStore
import com.skilledservices.platform.identity.domain.GoogleAccountLinkRequiredException
import com.skilledservices.platform.identity.domain.GoogleIdentityAlreadyLinkedException
import com.skilledservices.platform.identity.domain.GoogleIdentityEmailMismatchException
import com.skilledservices.platform.identity.domain.GoogleRegistrationRoleRequiredException
import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.EmailNotVerifiedException
import com.skilledservices.platform.profiles.application.VerificationRegistrationPort
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.shared.events.SessionRevoked
import com.skilledservices.platform.shared.events.SessionRotated
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Service
class AuthService(
    private val accountStore: AccountStore,
    private val verificationTrustService: VerificationRegistrationPort,
    private val refreshSessionStore: RefreshSessionStore,
    private val externalIdentityStore: ExternalIdentityStore,
    private val googleIdentityVerifier: GoogleIdentityVerifier,
    private val phoneAuthenticationTokens: PhoneAuthenticationTokenPort,
    private val emailVerificationIssuance: EmailVerificationIssuancePort,
    private val passwordHashPort: PasswordHashPort,
    private val accessTokenPort: AccessTokenPort,
    private val sessionPolicy: SessionPolicy,
    private val clock: Clock,
    private val events: ApplicationEventPublisher = ApplicationEventPublisher {},
) {
    private val secureRandom = SecureRandom()
    // Unknown and passwordless accounts must still pay the same password-verification cost.
    private val dummyPasswordHash by lazy { passwordHashPort.hash(UUID.randomUUID().toString()) }

    @Transactional
    fun registerCustomer(command: RegistrationCommand, context: ClientContext): AuthResult =
        register(command, AccountRole.CUSTOMER, context)

    @Transactional
    fun registerServiceProvider(command: RegistrationCommand, context: ClientContext): AuthResult =
        register(command, AccountRole.SERVICE_PROVIDER, context)

    @Transactional
    fun login(command: LoginCommand, context: ClientContext): AuthResult {
        return createAuthenticatedSession(authenticatePassword(command), context)
    }

    /** Browser OAuth login uses the same credential checks without creating an app refresh session. */
    @Transactional(readOnly = true)
    fun authenticatePassword(command: LoginCommand): Account {
        val email = normalizeEmail(command.email)
        val account = accountStore.findByEmail(email)
        val passwordHash = account?.passwordHash
        val matches = passwordHashPort.matches(command.password, passwordHash ?: dummyPasswordHash)
        if (account == null || passwordHash == null || !matches) {
            throw InvalidCredentialsException()
        }
        ensureActive(account)
        if (account.emailLoginVerificationRequired && !account.emailVerified) throw EmailNotVerifiedException()
        return account
    }

    @Transactional
    fun registerCustomerWithPhone(verificationToken: String, context: ClientContext): AuthResult =
        registerWithPhone(verificationToken, AccountRole.CUSTOMER, context)

    @Transactional
    fun registerServiceProviderWithPhone(verificationToken: String, context: ClientContext): AuthResult =
        registerWithPhone(verificationToken, AccountRole.SERVICE_PROVIDER, context)

    @Transactional
    fun loginWithPhone(verificationToken: String, context: ClientContext): AuthResult {
        val phone = phoneAuthenticationTokens.consumeAuthenticationToken(verificationToken)
        val account = accountStore.findByPhone(phone) ?: throw InvalidCredentialsException()
        ensureActive(account)
        return createAuthenticatedSession(account, context)
    }

    @Transactional
    fun authenticateWithGoogle(command: GoogleAuthCommand, context: ClientContext): AuthResult {
        val verified = googleIdentityVerifier.verifyIdToken(command.idToken)
        val now = clock.instant()
        val linked = externalIdentityStore.findByProviderAndSubject(ExternalIdentityProvider.GOOGLE, verified.subject)
        if (linked != null) {
            var account = accountStore.findByIdForUpdate(linked.accountId) ?: throw InvalidCredentialsException()
            ensureActive(account)
            val verifiedEmail = normalizeEmail(verified.email)
            if (account.email != verifiedEmail) {
                if (accountStore.findByEmail(verifiedEmail)?.id?.let { it != account.id } == true) {
                    throw GoogleIdentityAlreadyLinkedException()
                }
                account = accountStore.save(account.copy(email = verifiedEmail, emailVerified = true, updatedAt = now))
            } else if (!account.emailVerified) {
                account = accountStore.save(account.copy(emailVerified = true, updatedAt = now))
            }
            externalIdentityStore.save(linked.copy(verifiedEmail = verifiedEmail, lastLoginAt = now))
            return createAuthenticatedSession(account, context)
        }
        if (accountStore.findByEmail(normalizeEmail(verified.email)) != null) throw GoogleAccountLinkRequiredException()
        val role = command.requestedRole
        if (role !in setOf(AccountRole.CUSTOMER, AccountRole.SERVICE_PROVIDER)) throw GoogleRegistrationRoleRequiredException()
        val phone = command.phone?.trim()?.takeIf { it.isNotEmpty() }
        if (phone != null && accountStore.existsByPhone(phone)) throw DuplicateContactException("phone number")
        val account = accountStore.save(Account(
            id = UUID.randomUUID(), email = normalizeEmail(verified.email), phone = phone, passwordHash = null,
            status = AccountStatus.ACTIVE, roles = setOf(role!!), emailVerified = true, phoneVerified = false,
            credentialVersion = 1, createdAt = now, updatedAt = now, emailLoginVerificationRequired = false,
        ))
        verificationTrustService.initializePending(account.id, role.toMarketplaceSubjectType(), now)
        externalIdentityStore.save(ExternalIdentity(
            UUID.randomUUID(), account.id, ExternalIdentityProvider.GOOGLE, verified.subject,
            verified.email, now, now,
        ))
        return createAuthenticatedSession(account, context)
    }

    @Transactional
    fun linkGoogle(accountId: UUID, idToken: String): GoogleLinkResult {
        val account = accountStore.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        ensureActive(account)
        if (account.marketplaceMode == AccountRole.CUSTOMER && account.email == null) {
            throw MarketplaceModeContactReadOnlyException()
        }
        val verified = googleIdentityVerifier.verifyIdToken(idToken)
        val verifiedEmail = normalizeEmail(verified.email)
        if (account.email != null && !account.email.equals(verifiedEmail, ignoreCase = true)) {
            throw GoogleIdentityEmailMismatchException()
        }
        if (externalIdentityStore.findByProviderAndSubject(ExternalIdentityProvider.GOOGLE, verified.subject) != null ||
            externalIdentityStore.findByAccountAndProvider(accountId, ExternalIdentityProvider.GOOGLE) != null
        ) throw GoogleIdentityAlreadyLinkedException()
        if (accountStore.findByEmail(verifiedEmail)?.id?.let { it != accountId } == true) {
            throw GoogleIdentityAlreadyLinkedException()
        }
        val now = clock.instant()
        accountStore.save(account.copy(email = verifiedEmail, emailVerified = true, updatedAt = now))
        return GoogleLinkResult(externalIdentityStore.save(ExternalIdentity(
            UUID.randomUUID(), account.id, ExternalIdentityProvider.GOOGLE, verified.subject,
            verifiedEmail, now, now,
        )))
    }

    @Transactional
    fun refresh(rawRefreshToken: String, context: ClientContext): AuthResult {
        val sessionId = rawRefreshToken.substringBefore('.', "").let {
            runCatching { UUID.fromString(it) }.getOrElse { throw InvalidRefreshTokenException() }
        }
        val now = clock.instant()
        val session = refreshSessionStore.findByIdForUpdate(sessionId)
            ?: throw InvalidRefreshTokenException()
        if (!session.isUsableAt(now) || !constantTimeEquals(session.tokenHash, hashToken(rawRefreshToken))) {
            throw InvalidRefreshTokenException()
        }

        val account = accountStore.findById(session.accountId) ?: throw InvalidRefreshTokenException()
        ensureActive(account)
        if (session.credentialVersion != account.credentialVersion) {
            throw InvalidRefreshTokenException()
        }

        refreshSessionStore.save(session.copy(lastUsedAt = now, revokedAt = now))
        return createAuthenticatedSession(account, context, previousSessionId = sessionId)
    }

    @Transactional
    fun logout(sessionId: UUID, accountId: UUID) {
        val now = clock.instant()
        val session = refreshSessionStore.findByIdForUpdate(sessionId) ?: return
        if (session.accountId == accountId && session.revokedAt == null) {
            refreshSessionStore.save(session.copy(revokedAt = now))
            events.publishEvent(SessionRevoked(sessionId, accountId))
        }
    }

    private fun register(
        command: RegistrationCommand,
        role: AccountRole,
        context: ClientContext,
    ): AuthResult {
        val email = normalizeEmail(command.email)
        val phone = command.phone?.trim()?.takeIf { it.isNotEmpty() }
        PasswordPolicy.validate(command.password)
        if (accountStore.existsByEmail(email)) throw DuplicateContactException("email")
        if (phone != null && accountStore.existsByPhone(phone)) throw DuplicateContactException("phone number")

        val now = clock.instant()
        val account = accountStore.save(
            Account(
                id = UUID.randomUUID(),
                email = email,
                phone = phone,
                passwordHash = passwordHashPort.hash(command.password),
                status = AccountStatus.ACTIVE,
                roles = setOf(role),
                emailVerified = false,
                phoneVerified = false,
                credentialVersion = 1,
                createdAt = now,
                updatedAt = now,
                emailLoginVerificationRequired = true,
            ),
        )
        verificationTrustService.initializePending(
            accountId = account.id,
            subjectType = role.toMarketplaceSubjectType(),
            now = now,
        )
        emailVerificationIssuance.issueForRegistration(account)
        return createAuthenticatedSession(account, context)
    }

    private fun registerWithPhone(
        verificationToken: String,
        role: AccountRole,
        context: ClientContext,
    ): AuthResult {
        val phone = phoneAuthenticationTokens.consumeAuthenticationToken(verificationToken)
        if (accountStore.existsByPhone(phone)) throw DuplicateContactException("phone number")
        val now = clock.instant()
        val account = accountStore.save(
            Account(
                id = UUID.randomUUID(),
                email = null,
                phone = phone,
                passwordHash = null,
                status = AccountStatus.ACTIVE,
                roles = setOf(role),
                emailVerified = false,
                phoneVerified = true,
                credentialVersion = 1,
                createdAt = now,
                updatedAt = now,
                emailLoginVerificationRequired = false,
            ),
        )
        verificationTrustService.initializePending(account.id, role.toMarketplaceSubjectType(), now)
        return createAuthenticatedSession(account, context)
    }

    internal fun createAuthenticatedSession(account: Account, context: ClientContext, previousSessionId: UUID? = null): AuthResult {
        val now = clock.instant()
        val sessionId = UUID.randomUUID()
        val rawRefreshToken = "$sessionId.${randomSecret()}"
        val refreshExpiresAt = now.plus(sessionPolicy.refreshTokenTtl)
        refreshSessionStore.save(
            RefreshSession(
                id = sessionId,
                accountId = account.id,
                tokenHash = hashToken(rawRefreshToken),
                credentialVersion = account.credentialVersion,
                userAgent = context.userAgent?.take(512),
                ipAddress = context.ipAddress?.take(64),
                createdAt = now,
                expiresAt = refreshExpiresAt,
                lastUsedAt = null,
                revokedAt = null,
            ),
        )
        previousSessionId?.let { events.publishEvent(SessionRotated(it, sessionId)) }
        val accessToken = accessTokenPort.issue(account, sessionId, now)
        return AuthResult(
            account = account,
            verifications = verificationTrustService.findByAccountId(account.id),
            accessToken = accessToken.value,
            accessTokenExpiresAt = accessToken.expiresAt,
            refreshToken = rawRefreshToken,
            refreshTokenExpiresAt = refreshExpiresAt,
        )
    }

    private fun ensureActive(account: Account) {
        if (account.status != AccountStatus.ACTIVE) throw InactiveAccountException()
    }

    private fun normalizeEmail(email: String): String = email.trim().lowercase()

    private fun AccountRole.toMarketplaceSubjectType(): MarketplaceSubjectType = when (this) {
        AccountRole.CUSTOMER -> MarketplaceSubjectType.CUSTOMER
        AccountRole.SERVICE_PROVIDER -> MarketplaceSubjectType.PROVIDER
        AccountRole.ADMIN -> error("Administrator accounts do not have public marketplace verification")
    }

    private fun randomSecret(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun hashToken(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.US_ASCII),
            actual.toByteArray(StandardCharsets.US_ASCII),
        )
}
