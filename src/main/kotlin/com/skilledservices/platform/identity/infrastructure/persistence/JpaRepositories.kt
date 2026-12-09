package com.skilledservices.platform.identity.infrastructure.persistence

import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.identity.domain.AccountStatus

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface AccountJpaRepository : JpaRepository<AccountEntity, UUID> {
    fun existsByEmail(email: String): Boolean
    fun existsByPhone(phone: String): Boolean
    fun findByEmail(email: String): AccountEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountEntity a where a.email = :email")
    fun findByEmailForUpdate(@Param("email") email: String): AccountEntity?
    fun findByPhone(phone: String): AccountEntity?
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountEntity a where a.phone = :phone")
    fun findByPhoneForUpdate(@Param("phone") phone: String): AccountEntity?
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountEntity a where a.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): AccountEntity?
    @Query("select a.id as id, a.status as status from AccountEntity a where a.id in :ids")
    fun findStatuses(@Param("ids") ids: Set<UUID>): List<AccountStatusProjection>

    @Query("select a.id as id, a.gender as gender from AccountEntity a where a.id in :ids and a.status = :status")
    fun findGendersByStatus(@Param("ids") ids: Set<UUID>, @Param("status") status: AccountStatus): List<AccountGenderProjection>
}

interface AccountGenderProjection {
    fun getId(): UUID
    fun getGender(): AccountGender?
}

interface AccountStatusProjection {
    fun getId(): UUID
    fun getStatus(): com.skilledservices.platform.identity.domain.AccountStatus
}

interface ExternalIdentityJpaRepository : JpaRepository<ExternalIdentityEntity, UUID> {
    fun findByProviderAndProviderSubject(provider: com.skilledservices.platform.identity.domain.ExternalIdentityProvider, providerSubject: String): ExternalIdentityEntity?
    fun findByAccountIdAndProvider(accountId: UUID, provider: com.skilledservices.platform.identity.domain.ExternalIdentityProvider): ExternalIdentityEntity?
}

interface RefreshSessionJpaRepository : JpaRepository<RefreshSessionEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from RefreshSessionEntity s where s.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): RefreshSessionEntity?

    @Modifying(clearAutomatically = true)
    @Query(
        """
        update RefreshSessionEntity s
           set s.revokedAt = :revokedAt
         where s.accountId = :accountId
           and s.revokedAt is null
        """,
    )
    fun revokeAllForAccount(
        @Param("accountId") accountId: UUID,
        @Param("revokedAt") revokedAt: Instant,
    ): Int
}
