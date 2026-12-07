package com.skilledservices.platform.shared.events

import java.util.UUID

data class SessionRotated(val previousId: UUID, val replacementId: UUID)
data class SessionRevoked(val sessionId: UUID, val accountId: UUID)
