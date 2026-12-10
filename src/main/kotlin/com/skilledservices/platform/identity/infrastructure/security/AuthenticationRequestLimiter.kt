package com.skilledservices.platform.identity.infrastructure.security

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal data class RequestAllowance(val allowed: Boolean, val retryAfterSeconds: Long = 0)

/** Per-process, bounded protection before password hashing or OTP delivery. No account lockouts. */
@Component
class AuthenticationRequestLimiter(
    private val properties: RequestProtectionProperties,
    private val clock: Clock,
) {
    private data class Window(var count: Int, val expiresAt: Instant)
    private val windows = HashMap<String, Window>()
    private var nextCleanup = Instant.MIN

    @Synchronized
    internal fun consume(group: String, client: String, limit: Int): RequestAllowance {
        val now = clock.instant()
        if (!now.isBefore(nextCleanup)) {
            windows.entries.removeIf { !now.isBefore(it.value.expiresAt) }
            nextCleanup = now.plusSeconds(30)
        }
        val key = "$group:${client.take(128)}"
        var window = windows[key]
        if (window != null && !now.isBefore(window.expiresAt)) { windows.remove(key); window = null }
        if (window == null) {
            if (windows.size >= properties.maxTrackedClients) return RequestAllowance(false, 30)
            window = Window(0, now.plus(properties.authenticationWindow))
            windows[key] = window
        }
        if (window.count >= limit) {
            val seconds = (Duration.between(now, window.expiresAt).toMillis() + 999) / 1000
            return RequestAllowance(false, seconds.coerceAtLeast(1))
        }
        window.count++
        return RequestAllowance(true)
    }
}
