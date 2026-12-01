package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerification
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import java.util.UUID

internal fun MarketplaceVerification.withProviderApproval(provider: () -> MarketplaceVerification?): MarketplaceVerification =
    if (subjectType == MarketplaceSubjectType.CUSTOMER && status == MarketplaceVerificationStatus.PENDING &&
        submittedAt == null && provider()?.status == MarketplaceVerificationStatus.APPROVED
    ) copy(status = MarketplaceVerificationStatus.APPROVED) else this

internal fun MarketplaceVerificationStore.customerVerification(accountId: UUID): MarketplaceVerification? =
    findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.CUSTOMER)?.withProviderApproval {
        findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.PROVIDER)
    }
