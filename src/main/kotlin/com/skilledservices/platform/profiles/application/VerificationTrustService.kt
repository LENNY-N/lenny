package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.identity.application.AccountContactSnapshot
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.ProviderProfile
import com.skilledservices.platform.profiles.domain.ProviderProfileStore

import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.profiles.domain.ForbiddenVerificationAccessException
import com.skilledservices.platform.profiles.domain.InvalidVerificationEvidenceException
import com.skilledservices.platform.profiles.domain.InvalidVerificationTransitionException
import com.skilledservices.platform.profiles.domain.MAX_VERIFICATION_EVIDENCE_BYTES
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerification
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import com.skilledservices.platform.profiles.domain.ProfileRoleRequiredException
import com.skilledservices.platform.shared.storage.ProtectedObject
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectWriteOutcomeUnknownException
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import com.skilledservices.platform.shared.storage.ProtectedStorageProperties
import com.skilledservices.platform.shared.storage.ProtectedFileContentInspector
import com.skilledservices.platform.shared.events.PlatformNotification
import com.skilledservices.platform.shared.events.PlatformNotificationPort
import com.skilledservices.platform.profiles.domain.UnsupportedUploadTypeException
import com.skilledservices.platform.profiles.domain.UploadTooLargeException
import com.skilledservices.platform.profiles.domain.VerificationAlreadyPendingException
import com.skilledservices.platform.profiles.domain.VerificationDecision
import com.skilledservices.platform.profiles.domain.VerificationDecisionStore
import com.skilledservices.platform.profiles.domain.VerificationDecisionValue
import com.skilledservices.platform.profiles.domain.VerificationEvidence
import com.skilledservices.platform.profiles.domain.VerificationEvidenceDescriptor
import com.skilledservices.platform.profiles.domain.VerificationEvidencePolicy
import com.skilledservices.platform.profiles.domain.VerificationEvidenceStore
import com.skilledservices.platform.profiles.domain.VerificationNotFoundException
import com.skilledservices.platform.profiles.domain.VerificationPage
import com.skilledservices.platform.profiles.domain.VerificationSubmission
import com.skilledservices.platform.profiles.domain.VerificationSubmissionStore
import com.skilledservices.platform.profiles.domain.VerificationUploadObject
import org.springframework.stereotype.Service
import org.slf4j.LoggerFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class EvidenceUpload(
    val identifier: String,
    val type: String,
    val originalFilename: String,
    val contentType: String,
    val sizeBytes: Long,
    val openContent: () -> InputStream,
)

data class SubmissionWithEvidence(
    val submission: VerificationSubmission,
    val evidence: List<VerificationEvidence>,
)

data class VerificationDetailsResult(
    val verification: MarketplaceVerification,
    val submissions: List<SubmissionWithEvidence>,
    val decisions: List<VerificationDecision>,
    val applicant: VerificationApplicant? = null,
)

data class VerificationApplicant(
    val fullName: String?,
    val serviceArea: String?,
    val contact: AccountContactSnapshot,
    val provider: ProviderProfile?,
)

data class EvidenceDownload(
    val originalFilename: String,
    val contentType: String,
    val content: ByteArray,
)

@Service
class VerificationTrustService(
    private val verificationStore: MarketplaceVerificationStore,
    private val submissionStore: VerificationSubmissionStore,
    private val evidenceStore: VerificationEvidenceStore,
    private val decisionStore: VerificationDecisionStore,
    private val protectedObjectStore: ProtectedObjectStore,
    private val protectedObjectStorage: ProtectedObjectStorage,
    private val storageProperties: ProtectedStorageProperties,
    private val identityAccountQuery: IdentityAccountQuery,
    private val customerProfiles: CustomerProfileStore,
    private val providerProfiles: ProviderProfileStore,
    private val notifications: PlatformNotificationPort,
    private val clock: Clock,
    private val uploadRecovery: VerificationUploadRecovery,
    transactionManager: PlatformTransactionManager,
) : VerificationRegistrationPort {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val uploadTransaction = TransactionTemplate(transactionManager)
    @Transactional
    override fun initializePending(
        accountId: UUID,
        subjectType: MarketplaceSubjectType,
        now: Instant,
    ): MarketplaceVerification = verificationStore.save(
        MarketplaceVerification(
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
        ),
    )

    @Transactional(readOnly = true)
    override fun findByAccountId(accountId: UUID): List<MarketplaceVerification> {
        val entries = verificationStore.findByAccountId(accountId)
        return entries.map { verification ->
            verification.withProviderApproval { entries.find { it.subjectType == MarketplaceSubjectType.PROVIDER } }
        }
    }

    @Transactional(readOnly = true)
    fun getForCurrent(accountId: UUID, subjectType: MarketplaceSubjectType): VerificationDetailsResult {
        requireSubjectRole(accountId, subjectType)
        val verification = verificationStore.findByAccountIdAndSubjectType(accountId, subjectType)
            ?: throw VerificationNotFoundException()
        return details(verification.withProviderApproval {
            verificationStore.findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.PROVIDER)
        })
    }

    fun submit(accountId: UUID, subjectType: MarketplaceSubjectType, uploads: List<EvidenceUpload>): VerificationDetailsResult {
        return upload(accountId, subjectType, uploads, false)
    }

    fun updateProviderDocuments(accountId: UUID, uploads: List<EvidenceUpload>): VerificationDetailsResult =
        upload(accountId, MarketplaceSubjectType.PROVIDER, uploads, true)

    private fun upload(accountId: UUID, subjectType: MarketplaceSubjectType, uploads: List<EvidenceUpload>, documentsOnly: Boolean): VerificationDetailsResult {
        requireSubjectRole(accountId, subjectType)
        val maxBytes = minOf(MAX_VERIFICATION_EVIDENCE_BYTES, storageProperties.maxFileSizeBytes)
        validateUploadMetadata(subjectType, uploads, maxBytes, documentsOnly)
        val existing = verificationStore.findByAccountIdAndSubjectType(accountId, subjectType)
            ?: throw VerificationNotFoundException()
        if (!documentsOnly) requireSubmittable(existing.withProviderApproval {
            verificationStore.findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.PROVIDER)
        })
        if (!documentsOnly && identityAccountQuery.accountContact(accountId)?.demographicsProvided != true) {
            throw InvalidVerificationEvidenceException("Add date of birth and gender to your profile before submitting verification")
        }
        val objects = uploadRecovery.reserve(existing.id, uploads.size)
        var rolledBack = false
        val uncertainObjectIds = mutableSetOf<UUID>()
        try {
            return checkNotNull(uploadTransaction.execute {
                TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                    override fun afterCompletion(status: Int) {
                        rolledBack = status == TransactionSynchronization.STATUS_ROLLED_BACK
                    }
                })
                val verification = verificationStore.findByAccountIdAndSubjectTypeForUpdate(accountId, subjectType)
                    ?.takeIf { it.id == existing.id } ?: throw VerificationNotFoundException()
                if (!documentsOnly) requireSubmittable(verification.withProviderApproval {
                    verificationStore.findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.PROVIDER)
                })
                uploadRecovery.lockForUpload(objects)
                if (documentsOnly && (verification.currentSubmissionId == null || verification.status == MarketplaceVerificationStatus.PENDING)) {
                    throw InvalidVerificationTransitionException("Update documents after verification has been reviewed")
                }
                val updated = saveSubmission(verification, uploads, objects, maxBytes, documentsOnly) { uncertainObjectIds.add(it) }
                uploadRecovery.completeUpload(objects)
                details(updated)
            })
        } finally {
            if (rolledBack) {
                try {
                    uploadRecovery.reconcileAfterRollback(objects, uncertainObjectIds)
                } catch (_: Exception) {
                    logger.warn("Verification upload rollback cleanup deferred to reconciliation")
                }
            }
        }
    }

    private fun saveSubmission(
        verification: MarketplaceVerification,
        uploads: List<EvidenceUpload>,
        objects: List<VerificationUploadObject>,
        maxBytes: Long,
        documentsOnly: Boolean,
        onUncertainWrite: (UUID) -> Unit,
    ): MarketplaceVerification {
        val now = clock.instant()
        val submission = submissionStore.save(VerificationSubmission(UUID.randomUUID(), verification.id, now))
        val usesS3 = storageProperties.backend == "supabase-s3"
        val evidence = uploads.zip(objects).map { (upload, item) ->
            val contentType = upload.contentType.lowercase()
            val content = readValidatedContent(upload, contentType, maxBytes)
            // A successful S3 retry can leave an earlier PUT in flight.
            if (usesS3) onUncertainWrite(item.objectId)
            try {
                protectedObjectStorage.put(item.storageKey, content, contentType)
            } catch (exception: ProtectedObjectWriteOutcomeUnknownException) {
                onUncertainWrite(item.objectId)
                throw exception
            }
            protectedObjectStore.save(ProtectedObject(item.objectId, item.storageKey, verification.accountId, now))
            VerificationEvidence(
                id = UUID.randomUUID(),
                submissionId = submission.id,
                identifier = upload.identifier,
                type = upload.type,
                originalFilename = safeFilename(upload.originalFilename),
                contentType = contentType,
                sizeBytes = content.size.toLong(),
                protectedObjectId = item.objectId,
                uploadedAt = now,
            )
        }
        val retained = if (documentsOnly) {
            val replacedTypes = uploads.map { it.type }.toSet()
            evidenceStore.findBySubmissionId(checkNotNull(verification.currentSubmissionId))
                .filter { it.type !in replacedTypes }
                .map { it.copy(id = UUID.randomUUID(), submissionId = submission.id) }
        } else emptyList()
        if (evidence.size + retained.size > 10 || (evidence + retained).map { it.identifier }.distinct().size != evidence.size + retained.size) {
            throw InvalidVerificationEvidenceException("Document identifiers must be unique and the current submission may contain at most 10 files")
        }
        evidenceStore.saveAll(retained + evidence)
        if (documentsOnly) return verificationStore.save(verification.copy(currentSubmissionId = submission.id, updatedAt = now))
        return verificationStore.save(
            verification.copy(
                status = MarketplaceVerificationStatus.PENDING,
                submittedAt = now,
                currentSubmissionId = submission.id,
                reviewedAt = null,
                reviewerAdminId = null,
                decisionNote = null,
                updatedAt = now,
            ),
        )
    }

    @Transactional(readOnly = true)
    fun listForAdmin(
        adminId: UUID,
        subjectType: MarketplaceSubjectType?,
        status: MarketplaceVerificationStatus?,
        page: Int,
        size: Int,
    ): VerificationPage {
        requireAdmin(adminId)
        if (page < 0 || size !in 1..100) throw InvalidVerificationEvidenceException("page must be non-negative and size must be between 1 and 100")
        return verificationStore.findAll(subjectType, status, page, size)
    }

    @Transactional(readOnly = true)
    fun getForAdmin(adminId: UUID, verificationId: UUID): VerificationDetailsResult {
        requireAdmin(adminId)
        return adminDetails(verificationStore.findById(verificationId) ?: throw VerificationNotFoundException())
    }

    @Transactional
    fun decide(
        adminId: UUID,
        verificationId: UUID,
        decision: VerificationDecisionValue,
        reason: String,
        submissionId: UUID,
    ): VerificationDetailsResult {
        requireAdmin(adminId)
        val note = reason.trim()
        if (note.length !in 3..2000) throw InvalidVerificationTransitionException("A decision reason between 3 and 2000 characters is required")
        val verification = verificationStore.findByIdForUpdate(verificationId) ?: throw VerificationNotFoundException()
        if (verification.status != MarketplaceVerificationStatus.PENDING || verification.submittedAt == null) {
            throw InvalidVerificationTransitionException("Only a submitted pending verification can be decided")
        }
        if (verification.currentSubmissionId != submissionId) {
            throw InvalidVerificationTransitionException("The reviewed submission is no longer current. Reopen the verification before deciding.")
        }
        val now = clock.instant()
        val resultingStatus = MarketplaceVerificationStatus.valueOf(decision.name)
        val updated = verificationStore.save(
            verification.copy(
                status = resultingStatus,
                reviewedAt = now,
                reviewerAdminId = adminId,
                decisionNote = note,
                updatedAt = now,
            ),
        )
        decisionStore.save(
            VerificationDecision(UUID.randomUUID(), verification.id, resultingStatus, adminId, note, now),
        )
        notifications.publish(PlatformNotification(verification.accountId, "VERIFICATION_DECIDED", "Verification updated",
            "Your marketplace verification status is now $resultingStatus.", "VERIFICATION", verification.id))
        return adminDetails(updated)
    }

    @Transactional(readOnly = true)
    fun downloadEvidence(requesterId: UUID, evidenceId: UUID): EvidenceDownload {
        val evidence = evidenceStore.findById(evidenceId) ?: throw VerificationNotFoundException()
        val submission = submissionStore.findById(evidence.submissionId) ?: throw VerificationNotFoundException()
        val verification = verificationStore.findById(submission.verificationId) ?: throw VerificationNotFoundException()
        val isAdmin = identityAccountQuery.hasRole(requesterId, AccountRole.ADMIN)
        if (verification.accountId != requesterId && !isAdmin) throw ForbiddenVerificationAccessException()
        val protectedObject = protectedObjectStore.findById(evidence.protectedObjectId) ?: throw VerificationNotFoundException()
        if (protectedObject.createdBy != verification.accountId) throw VerificationNotFoundException()
        return EvidenceDownload(
            originalFilename = evidence.originalFilename,
            contentType = evidence.contentType,
            content = protectedObjectStorage.get(protectedObject.storageKey),
        )
    }

    private fun details(verification: MarketplaceVerification): VerificationDetailsResult {
        val ordered = submissionStore.findByVerificationId(verification.id)
            .sortedByDescending { it.id == verification.currentSubmissionId }
        val submissions = ordered.map {
            SubmissionWithEvidence(it, evidenceStore.findBySubmissionId(it.id))
        }
        return VerificationDetailsResult(verification, submissions, decisionStore.findByVerificationId(verification.id))
    }

    private fun adminDetails(verification: MarketplaceVerification): VerificationDetailsResult {
        val detail = details(verification)
        val accountId = verification.accountId
        val contact = identityAccountQuery.accountContact(accountId) ?: return detail
        val applicant = when (verification.subjectType) {
            MarketplaceSubjectType.CUSTOMER -> {
                val profile = customerProfiles.findByAccountId(accountId)
                VerificationApplicant(profile?.fullName, profile?.serviceAreaName, contact, null)
            }
            MarketplaceSubjectType.PROVIDER -> {
                val profile = providerProfiles.findByAccountId(accountId)
                VerificationApplicant(profile?.fullName, profile?.serviceArea, contact, profile)
            }
        }
        return detail.copy(applicant = applicant)
    }

    private fun requireSubmittable(verification: MarketplaceVerification) {
        if (verification.status == MarketplaceVerificationStatus.APPROVED) {
            throw InvalidVerificationTransitionException("An approved verification cannot be resubmitted")
        }
        if (verification.status == MarketplaceVerificationStatus.PENDING && verification.submittedAt != null) {
            throw VerificationAlreadyPendingException()
        }
    }

    private fun validateUploadMetadata(subjectType: MarketplaceSubjectType, uploads: List<EvidenceUpload>, maxBytes: Long, documentsOnly: Boolean) {
        val descriptors = uploads.map { VerificationEvidenceDescriptor(it.identifier, it.type) }
        if (documentsOnly) VerificationEvidencePolicy.validateProviderDocuments(descriptors)
        else VerificationEvidencePolicy.validate(subjectType, descriptors)
        val configuredTypes = storageProperties.allowedContentTypes.map(String::lowercase).toSet()
        uploads.forEach {
            if (it.sizeBytes <= 0) throw InvalidVerificationEvidenceException("Evidence files cannot be empty")
            if (it.sizeBytes > maxBytes) throw UploadTooLargeException(maxBytes)
            val contentType = it.contentType.lowercase()
            if (contentType !in configuredTypes || !VerificationEvidencePolicy.allowsContentType(it.identifier, contentType)) {
                throw UnsupportedUploadTypeException(it.contentType)
            }
            safeFilename(it.originalFilename)
        }
    }

    private fun readValidatedContent(upload: EvidenceUpload, contentType: String, maxBytes: Long): ByteArray {
        val content = try {
            upload.openContent().use { it.readNBytes(maxBytes.toInt() + 1) }
        } catch (_: IOException) {
            throw InvalidVerificationEvidenceException("Evidence file could not be read")
        }
        if (content.size.toLong() > maxBytes) throw UploadTooLargeException(maxBytes)
        if (content.size.toLong() != upload.sizeBytes) {
            throw InvalidVerificationEvidenceException("Evidence file length does not match the uploaded part")
        }
        val valid = if (contentType == "application/pdf") VerificationPdfInspector.isValid(content)
            else ProtectedFileContentInspector.matches(contentType, content)
        if (!valid) throw InvalidVerificationEvidenceException("Evidence content does not match its declared file type")
        return content
    }

    private fun safeFilename(filename: String): String {
        val safe = runCatching { Path.of(filename.replace('\\', '/')).fileName.toString() }.getOrDefault("").trim()
        if (safe.isEmpty() || safe.length > 255 || safe.contains('\u0000')) {
            throw InvalidVerificationEvidenceException("Evidence filename is invalid")
        }
        return safe
    }

    private fun requireSubjectRole(accountId: UUID, subjectType: MarketplaceSubjectType) {
        val role = when (subjectType) {
            MarketplaceSubjectType.CUSTOMER -> AccountRole.CUSTOMER
            MarketplaceSubjectType.PROVIDER -> AccountRole.SERVICE_PROVIDER
        }
        if (!identityAccountQuery.hasActiveRole(accountId, role)) throw ProfileRoleRequiredException()
    }

    private fun requireAdmin(accountId: UUID) {
        if (!identityAccountQuery.hasRole(accountId, AccountRole.ADMIN)) throw ForbiddenVerificationAccessException()
    }

}
