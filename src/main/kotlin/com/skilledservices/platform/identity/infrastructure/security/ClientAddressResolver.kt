package com.skilledservices.platform.identity.infrastructure.security

import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletRequestWrapper
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.web.util.matcher.IpAddressMatcher

internal class ClientAddressResolver(cidrs: List<String>) {
    private val trusted = cidrs.map(::IpAddressMatcher)
    fun resolve(request: HttpServletRequest): String {
        // ForwardedHeaderFilter wraps the original transport request. Public direct peers cannot
        // pick a different throttle key simply by supplying Forwarded or X-Forwarded-For.
        var transport: ServletRequest = request
        var depth = 0
        while (transport is ServletRequestWrapper && depth++ < 32) transport = transport.request
        val peer = transport.remoteAddr.orEmpty()
        return if (trusted.any { runCatching { it.matches(peer) }.getOrDefault(false) }) request.remoteAddr.orEmpty() else peer
    }
}
