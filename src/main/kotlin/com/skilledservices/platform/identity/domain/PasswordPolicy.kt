package com.skilledservices.platform.identity.domain

object PasswordPolicy {
    const val MIN_LENGTH = 8
    const val MAX_BYTES = 72

    private val common = setOf(
        "password", "password1", "password123", "password1234", "passw0rd", "qwertyuiop", "qwerty123",
        "abc12345", "letmein123", "iloveyou", "admin123", "welcome1", "lenny123",
    )

    fun validate(password: String) {
        if (password.codePointCount(0, password.length) < MIN_LENGTH || password.isBlank()) {
            throw PasswordPolicyException("Choose a password with at least 8 characters")
        }
        if (password.encodeToByteArray().size > MAX_BYTES) {
            throw PasswordPolicyException("Password must fit within 72 UTF-8 bytes")
        }
        val comparable = password.trim().lowercase()
        if (comparable in common || comparable.all(Char::isDigit) || comparable.toSet().size == 1) {
            throw PasswordPolicyException("Choose a less predictable password. Common, numeric-only, and repeated-character passwords are blocked")
        }
    }
}

class PasswordPolicyException(message: String) : IdentityException(message, "identity.password_policy")
