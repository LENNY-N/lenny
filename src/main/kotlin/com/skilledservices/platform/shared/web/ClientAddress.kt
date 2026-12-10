package com.skilledservices.platform.shared.web

import jakarta.servlet.http.HttpServletRequest

const val CLIENT_ADDRESS_ATTRIBUTE = "lenny.security.clientAddress"

fun HttpServletRequest.securityClientAddress(): String =
    getAttribute(CLIENT_ADDRESS_ATTRIBUTE)?.toString() ?: remoteAddr.orEmpty()
