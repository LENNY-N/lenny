package com.skilledservices.platform.identity.infrastructure.security

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("platform.request-protection")
data class RequestProtectionProperties(
    val maxJsonBodyBytes: Int = 262_144,
    val authenticationWindow: Duration = Duration.ofMinutes(5),
    val loginLimit: Int = 60,
    val registrationLimit: Int = 120,
    val recoveryLimit: Int = 30,
    val refreshLimit: Int = 300,
    val maxTrackedClients: Int = 10_000,
    // Preserve existing local/Docker reverse proxies. Production can narrow this to its ingress peers.
    val trustedProxyCidrs: List<String> = listOf("127.0.0.0/8", "::1/128", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"),
) {
    init {
        require(maxJsonBodyBytes in 256..16_777_216)
        require(!authenticationWindow.isNegative && !authenticationWindow.isZero)
        require(listOf(loginLimit, registrationLimit, recoveryLimit, refreshLimit).all { it in 1..100_000 })
        require(maxTrackedClients in 1..100_000)
    }
}
