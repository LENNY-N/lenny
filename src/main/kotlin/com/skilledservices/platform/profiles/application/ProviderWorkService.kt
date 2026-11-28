package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.profiles.domain.MAX_PROVIDER_WORK_SAMPLES
import com.skilledservices.platform.profiles.domain.ProfileInvalidException
import com.skilledservices.platform.profiles.domain.ProfileNotFoundException
import com.skilledservices.platform.profiles.domain.ProfilePhotoNotFoundException
import com.skilledservices.platform.profiles.domain.ProfileRoleRequiredException
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

private const val WORK_PHOTO_DIRECTORY = "provider-work-photos"
internal const val WORK_PHOTO_PATH = "/api/v1/providers/{providerId}/previous-work/{photoId}/photo"

private fun workPhotoUrl(providerId: UUID, photoId: UUID): String =
    WORK_PHOTO_PATH.replace("{providerId}", providerId.toString()).replace("{photoId}", photoId.toString())

@Service
class ProviderWorkService(
    private val accounts: AccountStore,
    private val profiles: ProviderProfileStore,
    private val photos: ProfilePhotoService,
    private val objects: ProtectedObjectStore,
    private val jdbc: JdbcTemplate,
) {
    @Transactional
    fun add(providerId: UUID, title: String, description: String, photo: ProfilePhotoUpload): ProviderWorkSample {
        val sample = cleanWorkSample(ProviderWorkSample(title, description, null))
        accounts.lockActiveProfileAccount(providerId)
        val profile = profiles.findByAccountId(providerId) ?: throw ProfileNotFoundException()
        if (profile.previousWork.size >= MAX_PROVIDER_WORK_SAMPLES) {
            throw ProfileInvalidException("Previous Work can contain up to $MAX_PROVIDER_WORK_SAMPLES items")
        }

        val image = photos.storeImage(providerId, WORK_PHOTO_DIRECTORY, photo)
        val created = sample.copy(imageUrl = workPhotoUrl(providerId, image.id))
        profiles.save(profile.copy(previousWork = profile.previousWork + created, updatedAt = image.createdAt))
        return created
    }

    @Transactional(readOnly = true)
    fun download(providerId: UUID, photoId: UUID): ProfilePhotoDownload {
        val url = workPhotoUrl(providerId, photoId)
        if (profiles.findByAccountId(providerId)?.previousWork?.none { it.imageUrl == url } != false) {
            throw ProfilePhotoNotFoundException()
        }
        return photos.downloadImage(providerId, WORK_PHOTO_DIRECTORY, photoId)
    }

    internal fun removeUnusedPhotos(providerId: UUID, existing: List<ProviderWorkSample>, updated: List<ProviderWorkSample>) {
        val removedUrls = existing.mapNotNull { it.imageUrl }.toSet() - updated.mapNotNull { it.imageUrl }.toSet()
        val prefix = "/api/v1/providers/$providerId/previous-work/"
        for (url in removedUrls.filter { it.startsWith(prefix) && it.endsWith("/photo") }) {
            val photoId = runCatching { UUID.fromString(url.removePrefix(prefix).removeSuffix("/photo")) }.getOrNull()
                ?: continue
            if (url != workPhotoUrl(providerId, photoId)) continue
            val image = photos.findImage(providerId, WORK_PHOTO_DIRECTORY, photoId) ?: continue
            jdbc.update("insert into account_file_deletions (storage_key) values (?) on conflict do nothing", image.storageKey)
            objects.deleteById(image.id)
        }
    }
}

internal fun AccountStore.lockActiveProfileAccount(accountId: UUID) {
    if (findByIdForUpdate(accountId)?.status != AccountStatus.ACTIVE) throw ProfileRoleRequiredException()
}

internal fun cleanWorkSample(sample: ProviderWorkSample): ProviderWorkSample {
    val title = sample.title.trim()
    val description = sample.description.trim()
    if (title.length !in 2..160) throw ProfileInvalidException("work title must contain between 2 and 160 characters")
    if (description.length !in 2..2000) throw ProfileInvalidException("work description must contain between 2 and 2000 characters")
    return sample.copy(title = title, description = description)
}
