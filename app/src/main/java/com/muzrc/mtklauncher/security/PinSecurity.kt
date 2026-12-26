package com.muzrc.mtklauncher.security

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

object PinSecurity {

    private const val SALT_BYTES = 16
    private const val HASH_ITERATIONS = 10_000

    fun generateSalt(): String {
        val bytes = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun hashPin(pin: String, saltBase64: String): String {
        val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
        val digest = MessageDigest.getInstance("SHA-256")
        var current = pin.toByteArray(Charsets.UTF_8) + salt
        repeat(HASH_ITERATIONS) {
            digest.reset()
            current = digest.digest(current)
        }
        return Base64.encodeToString(current, Base64.NO_WRAP)
    }

    fun verifyPin(inputPin: String, storedHash: String, saltBase64: String): Boolean {
        if (storedHash.isBlank() || saltBase64.isBlank()) return false
        return try {
            val expected = Base64.decode(storedHash, Base64.NO_WRAP)
            val actual = Base64.decode(hashPin(inputPin, saltBase64), Base64.NO_WRAP)
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }
}
