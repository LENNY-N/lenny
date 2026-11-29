package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.profiles.domain.VerificationUploadObject
import com.skilledservices.platform.profiles.domain.VerificationUploadRecoveryStore
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import com.skilledservices.platform.shared.storage.ProtectedStorageUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

@Service
class VerificationUploadRecovery(
    private val recoveryStore: VerificationUploadRecoveryStore,
    private val protectedObjects: ProtectedObjectStore,
    private val storage: ProtectedObjectStorage,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun reserve(verificationId: UUID, count: Int): List<VerificationUploadObject> {
        val objects = List(count) { VerificationUploadObject(UUID.randomUUID(), verificationId) }
        recoveryStore.add(objects, clock.instant().plusSeconds(60))
        return objects
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun lockForUpload(objects: List<VerificationUploadObject>) {
        // The worker skips locked reservations. If it got there first, abort before writing any bytes.
        if (recoveryStore.lockByIds(objects.map { it.objectId }).size != objects.size) {
            throw ProtectedStorageUnavailableException()
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun completeUpload(objects: List<VerificationUploadObject>) {
        recoveryStore.remove(objects.map { it.objectId })
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun reconcileAfterRollback(objects: List<VerificationUploadObject>) {
        reconcile(recoveryStore.lockByIds(objects.map { it.objectId }))
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    @Transactional
    fun reconcileDue() {
        reconcile(recoveryStore.lockDue(clock.instant()))
    }

    private fun reconcile(objects: List<VerificationUploadObject>) {
        for (item in objects) {
            // Check authoritative metadata after the upload transaction has released the reservation lock.
            if (protectedObjects.findById(item.objectId) == null) {
                try {
                    storage.delete(item.storageKey)
                } catch (_: Exception) {
                    recoveryStore.defer(item.objectId, clock.instant().plusSeconds(300))
                    logger.warn("Verification upload cleanup failed and will retry")
                    continue
                }
            }
            recoveryStore.remove(listOf(item.objectId))
        }
    }
}
