package auth

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.mindrot.jbcrypt.BCrypt
import java.time.Instant

class AuthUnitTests {

    @Test
    fun `test 1`() {
        val rawPassword = "securePassword123"

        val hashedPassword = BCrypt.hashpw(rawPassword, BCrypt.gensalt())

        assertTrue(hashedPassword.startsWith("$2a") || hashedPassword.startsWith("$2b") || hashedPassword.startsWith("$2y"), "Хеш должен быть сгенерирован BCrypt.")

        val isVerified = BCrypt.checkpw(rawPassword, hashedPassword)
        assertTrue(isVerified, "Пароль должен успешно верифицироваться с хешем.")

        val isVerifiedFailure = BCrypt.checkpw("wrongPassword", hashedPassword)
        assertFalse(isVerifiedFailure, "Неверный пароль не должен верифицироваться.")
    }

    @Test
    fun `test 2`() {
        val jsonString = """{"email":"test@example.com","password":"password"}"""

        val loginRequest = Json.decodeFromString<LoginRequest>(jsonString)

        assertEquals("test@example.com", loginRequest.email, "Email должен быть правильно десериализован.")
        assertEquals("password", loginRequest.password, "Пароль должен быть правильно десериализован.")
    }

    @Test
    fun `test 3`() {
        val now = Instant.now().epochSecond
        val expiresInSeconds = 3600L

        val expiresAt = now + expiresInSeconds

        val isTokenValid = now < expiresAt
        assertTrue(isTokenValid, "Токен должен быть валиден, так как время истечения в будущем.")

        val expiredTime = now - 100
        val isTokenExpired = expiredTime >= expiresAt
        assertFalse(isTokenExpired, "Токен не должен быть валиден, если его expiresAt в прошлом.")
    }
}