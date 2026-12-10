package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.infrastructure.security.PasswordHashAdapter
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import kotlin.test.*

class PasswordHashAdapterTest {
    @Test
    fun `wrong and overlong multibyte passwords fail without an exception or bcrypt truncation`() {
        val adapter = PasswordHashAdapter(BCryptPasswordEncoder(4))
        val hash = adapter.hash("secure-password")
        assertTrue(adapter.matches("secure-password", hash))
        for (password in listOf("wrong-password", "a".repeat(73), "ሀ".repeat(30))) assertFalse(adapter.matches(password, hash))
    }
}
