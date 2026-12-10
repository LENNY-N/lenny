package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.shared.storage.ProtectedPdfInspector

internal object VerificationPdfInspector {
    fun isValid(content: ByteArray): Boolean = ProtectedPdfInspector.isValid(content)
}
