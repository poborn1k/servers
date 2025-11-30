import auth.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.sql.Connection

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthE2ETest {

    private val json = Json { ignoreUnknownKeys = true }

    lateinit var db: Database

    @BeforeAll
    fun setupDatabase() {
        db = Database.connect(
            url = "jdbc:sqlite:auth.db",
            driver = "org.sqlite.JDBC"
        )

        TransactionManager.manager.defaultIsolationLevel = Connection.TRANSACTION_SERIALIZABLE

        transaction(db) {
            SchemaUtils.drop(Users)
            SchemaUtils.create(Users)
        }
    }

    @Test
    fun testRegisterLoginValidateLogoutFlow() = testApplication {
        application {
            authModule(db)
        }

        val registerBody = json.encodeToString(RegisterRequest("pobik", "email@email.com", "password123"))
        val registerResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(registerBody)
        }
        assertEquals(HttpStatusCode.OK, registerResp.status)
        val registerText = registerResp.bodyAsText()
        val tokenResp = json.decodeFromString<TokenResponse>(registerText)
        assertTrue(tokenResp.user_id > 0)
        assertTrue(tokenResp.token.isNotBlank())

        val validateResp = client.get("/auth/validate") {
            header("Authorization", "Bearer ${tokenResp.token}")
        }
        assertEquals(HttpStatusCode.OK, validateResp.status)
        val validateBody = validateResp.bodyAsText()
        assertTrue(validateBody.contains("\"user_id\":${tokenResp.user_id}"))

        val logoutBody = json.encodeToString(LogoutRequest(tokenResp.token))
        val logoutResp = client.post("/auth/logout") {
            contentType(ContentType.Application.Json)
            setBody(logoutBody)
        }
        assertEquals(HttpStatusCode.OK, logoutResp.status)

        val afterValidate = client.get("/auth/validate") {
            header("Authorization", "Bearer ${tokenResp.token}")
        }
        assertEquals(HttpStatusCode.Unauthorized, afterValidate.status)
    }

    @Test
    fun testLoginWithWrongCredentials() = testApplication {
        application { authModule(db) }

        val registerBody = json.encodeToString(RegisterRequest("pavel", "pavel@example.com", "mypwd"))
        val r = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(registerBody)
        }
        assertEquals(HttpStatusCode.OK, r.status)

        val loginBody = json.encodeToString(LoginRequest("pavel@example.com", "wrongpwd"))
        val loginResp = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(loginBody)
        }
        assertEquals(HttpStatusCode.Unauthorized, loginResp.status)
        val msg = json.decodeFromString<MessageResponse>(loginResp.bodyAsText())
        assertEquals("Invalid credentials", msg.message)
    }

    @Test
    fun testResetConfirmChangesPasswordAndInvalidatesOldTokens() = testApplication {
        application { authModule(db) }

        val reg = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(RegisterRequest("kate", "kate@example.com", "oldpwd")))
        }
        assertEquals(HttpStatusCode.OK, reg.status)
        val token1 = json.decodeFromString<TokenResponse>(reg.bodyAsText()).token

        val resetConfirmBody = json.encodeToString(ResetConfirmRequest("kate@example.com", "newpwd"))
        val rc = client.post("/auth/reset/confirm") {
            contentType(ContentType.Application.Json)
            setBody(resetConfirmBody)
        }
        assertEquals(HttpStatusCode.OK, rc.status)
        val token2 = json.decodeFromString<TokenResponse>(rc.bodyAsText()).token
        assertNotEquals(token1, token2)

        val validateOld = client.get("/auth/validate") {
            header("Authorization", "Bearer $token1")
        }
        assertEquals(HttpStatusCode.Unauthorized, validateOld.status)

        val loginResp = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(LoginRequest("kate@example.com", "newpwd")))
        }
        assertEquals(HttpStatusCode.OK, loginResp.status)
    }
}