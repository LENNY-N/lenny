package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.profiles.domain.CustomerProfile
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.ProfileNotFoundException
import com.skilledservices.platform.profiles.domain.ProfilePhotoInvalidException
import com.skilledservices.platform.profiles.domain.ProfilePhotoNotFoundException
import com.skilledservices.platform.profiles.domain.ProfilePhotoTooLargeException
import com.skilledservices.platform.profiles.domain.ProfilePhotoUnsupportedTypeException
import com.skilledservices.platform.profiles.domain.ProviderProfile
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.shared.storage.ProtectedObject
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import com.skilledservices.platform.shared.storage.ProtectedUploadPolicy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.io.ByteArrayInputStream
import java.time.Clock
import java.util.UUID
import javax.imageio.ImageIO

data class ProfilePhotoUpload(val contentType: String, val content: ByteArray)
data class ProfilePhotoResult(val profilePhotoUrl: String)
data class ProfilePhotoDownload(val contentType: String, val content: ByteArray)

object ProfilePhotoUrls {
    fun own(objectId: UUID): String = "/api/v1/me/profile-photo?v=$objectId"
    fun publicProvider(providerId: UUID, objectId: UUID): String =
        "/api/v1/providers/$providerId/profile-photo?v=$objectId"
}

@Service
class ProfilePhotoObjectCleanupService(
    private val protectedObjects: ProtectedObjectStore,
    private val storage: ProtectedObjectStorage,
    private val accounts: AccountStore,
    private val customers: CustomerProfileStore,
    private val providers: ProviderProfileStore,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun delete(objectId: UUID) {
        val protectedObject = protectedObjects.findById(objectId) ?: return
        val accountId = protectedObject.createdBy
        if (accounts.findByIdForUpdate(accountId) == null) return
        if (customers.findByAccountId(accountId)?.profilePhotoObjectId == objectId ||
            providers.findByAccountId(accountId)?.profilePhotoObjectId == objectId) return
        storage.delete(protectedObject.storageKey)
        protectedObjects.deleteById(objectId)
    }
}

@Service
class ProfilePhotoService(
    private val accounts: AccountStore,
    private val customerProfiles: CustomerProfileStore,
    private val providerProfiles: ProviderProfileStore,
    private val protectedObjects: ProtectedObjectStore,
    private val storage: ProtectedObjectStorage,
    private val uploadPolicy: ProtectedUploadPolicy,
    private val cleanup: ProfilePhotoObjectCleanupService,
    private val clock: Clock,
) {
    @Transactional
    fun replace(accountId: UUID, upload: ProfilePhotoUpload): ProfilePhotoResult {
        accounts.lockActiveProfileAccount(accountId)
        val target = target(accountId)
        val image = storeImage(accountId, "profile-photos", upload)
        val replacedObjectId = target.photoObjectId
        target.save(image.id, image.createdAt)
        registerCommittedObjectCleanup(replacedObjectId)
        return ProfilePhotoResult(ProfilePhotoUrls.own(image.id))
    }

    @Transactional
    fun remove(accountId: UUID) {
        accounts.lockActiveProfileAccount(accountId)
        val target = target(accountId)
        val removedObjectId = target.photoObjectId ?: return
        target.save(null, clock.instant())
        registerCommittedObjectCleanup(removedObjectId)
    }

    @Transactional(readOnly = true)
    fun downloadOwn(accountId: UUID, expectedObjectId: UUID? = null): ProfilePhotoDownload {
        val objectId = target(accountId).photoObjectId ?: throw ProfilePhotoNotFoundException()
        if (expectedObjectId != null && expectedObjectId != objectId) throw ProfilePhotoNotFoundException()
        return downloadImage(accountId, "profile-photos", objectId)
    }

    @Transactional(readOnly = true)
    fun downloadPublicProvider(providerId: UUID, expectedObjectId: UUID? = null): ProfilePhotoDownload {
        val profile = providerProfiles.findByAccountId(providerId) ?: throw ProfilePhotoNotFoundException()
        val objectId = profile.profilePhotoObjectId ?: throw ProfilePhotoNotFoundException()
        if (expectedObjectId != null && expectedObjectId != objectId) throw ProfilePhotoNotFoundException()
        return downloadImage(providerId, "profile-photos", objectId)
    }

    @Transactional(readOnly = true)
    fun downloadCustomer(customerId: UUID, expectedObjectId: UUID? = null): ProfilePhotoDownload {
        val objectId = customerProfiles.findByAccountId(customerId)?.profilePhotoObjectId ?: throw ProfilePhotoNotFoundException()
        if (expectedObjectId != null && expectedObjectId != objectId) throw ProfilePhotoNotFoundException()
        return downloadImage(customerId, "profile-photos", objectId)
    }

    internal fun storeImage(ownerId: UUID, directory: String, upload: ProfilePhotoUpload): ProtectedObject {
        val format = validate(upload)
        val objectId = UUID.randomUUID()
        val storageKey = "$directory/$ownerId/$objectId/$format"
        registerRollbackCleanup(storageKey)
        storage.put(storageKey, upload.content, contentType(storageKey))
        return protectedObjects.save(ProtectedObject(objectId, storageKey, ownerId, clock.instant()))
    }

    internal fun downloadImage(ownerId: UUID, directory: String, objectId: UUID): ProfilePhotoDownload {
        val image = findImage(ownerId, directory, objectId) ?: throw ProfilePhotoNotFoundException()
        return ProfilePhotoDownload(contentType(image.storageKey), storage.get(image.storageKey))
    }

    internal fun findImage(ownerId: UUID, directory: String, objectId: UUID): ProtectedObject? =
        protectedObjects.findById(objectId)?.takeIf {
            it.createdBy == ownerId && it.storageKey.startsWith("$directory/$ownerId/$objectId/")
        }

    private fun validate(upload: ProfilePhotoUpload): String {
        if (upload.content.isEmpty()) throw ProfilePhotoInvalidException("Profile photo cannot be empty")
        if (upload.content.size.toLong() > uploadPolicy.maxFileSizeBytes) {
            throw ProfilePhotoTooLargeException(uploadPolicy.maxFileSizeBytes)
        }
        val contentType = upload.contentType.trim().lowercase()
        val expectedFormat = when (contentType) {
            "image/jpeg" -> "jpeg"
            "image/png" -> "png"
            else -> throw ProfilePhotoUnsupportedTypeException(contentType.ifBlank { "unknown" })
        }
        try {
            ByteArrayInputStream(upload.content).use { bytes ->
                ImageIO.createImageInputStream(bytes).use { imageInput ->
                    if (imageInput == null) throw ProfilePhotoInvalidException("Profile photo content is not a valid image")
                    val readers = ImageIO.getImageReaders(imageInput)
                    if (!readers.hasNext()) throw ProfilePhotoInvalidException("Profile photo content is not a valid image")
                    val reader = readers.next()
                    try {
                        reader.input = imageInput
                        val actualFormat = reader.formatName.lowercase()
                        if (actualFormat != expectedFormat && !(expectedFormat == "jpeg" && actualFormat == "jpg")) {
                            throw ProfilePhotoInvalidException("Profile photo content does not match its declared content type")
                        }
                        val width = reader.getWidth(0)
                        val height = reader.getHeight(0)
                        if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > 25_000_000L) {
                            throw ProfilePhotoInvalidException("Profile photo dimensions are invalid or too large")
                        }
                        if (reader.read(0) == null) throw ProfilePhotoInvalidException("Profile photo cannot be decoded")
                    } finally {
                        reader.dispose()
                    }
                }
            }
        } catch (exception: ProfilePhotoInvalidException) {
            throw exception
        } catch (exception: Exception) {
            throw ProfilePhotoInvalidException("Profile photo content is malformed")
        }
        return expectedFormat
    }

    private fun target(accountId: UUID): ProfileTarget {
        val roles = accounts.findById(accountId)?.activeRoles.orEmpty()
        if (AccountRole.CUSTOMER in roles) {
            customerProfiles.findByAccountId(accountId)?.let { return CustomerTarget(it, customerProfiles) }
        }
        if (AccountRole.SERVICE_PROVIDER in roles) {
            providerProfiles.findByAccountId(accountId)?.let { return ProviderTarget(it, providerProfiles) }
        }
        throw ProfileNotFoundException()
    }

    private fun registerRollbackCleanup(storageKey: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) {
                if (status == TransactionSynchronization.STATUS_ROLLED_BACK) runCatching { storage.delete(storageKey) }
            }
        })
    }

    private fun registerCommittedObjectCleanup(objectId: UUID?) {
        if (objectId == null || !TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                runCatching { cleanup.delete(objectId) }
            }
        })
    }

    private fun contentType(storageKey: String): String = when (storageKey.substringAfterLast('/')) {
        "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> throw ProfilePhotoNotFoundException()
    }

    private sealed interface ProfileTarget {
        val photoObjectId: UUID?
        fun save(objectId: UUID?, updatedAt: java.time.Instant)
    }

    private class CustomerTarget(
        private val profile: CustomerProfile,
        private val store: CustomerProfileStore,
    ) : ProfileTarget {
        override val photoObjectId = profile.profilePhotoObjectId
        override fun save(objectId: UUID?, updatedAt: java.time.Instant) {
            store.save(profile.copy(profilePhotoObjectId = objectId, updatedAt = updatedAt))
        }
    }

    private class ProviderTarget(
        private val profile: ProviderProfile,
        private val store: ProviderProfileStore,
    ) : ProfileTarget {
        override val photoObjectId = profile.profilePhotoObjectId
        override fun save(objectId: UUID?, updatedAt: java.time.Instant) {
            store.save(profile.copy(profilePhotoObjectId = objectId, updatedAt = updatedAt))
        }
    }
}
