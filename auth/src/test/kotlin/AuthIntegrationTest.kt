import auth.*
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.*
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthIntegrationTest {

    private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    private lateinit var client: HttpClient
    private lateinit var db: Database
    private val port = 8082

    @BeforeAll
    fun setup() {
        db = Database.connect("jdbc:sqlite:integration_auth.db", driver = "org.sqlite.JDBC")
        transaction(db) {
            SchemaUtils.create(Users, Tokens)
        }

        server = embeddedServer(Netty, port = port) {
            authModule(db = db)
        }.start()

        client = HttpClient(CIO) {
            install(ContentNegotiation) { json() }
        }
    }

    @AfterAll
    fun teardown() {
        server.stop(1000, 2000)
        client.close()
        transaction(db) {
            Tokens.deleteAll()
            Users.deleteAll()
        }
    }

    @Test
    fun testRegisterAndValidateToken() = runBlocking {
        // --- Регистрация ---
        val registerReq = RegisterRequest("TestUser", "test@example.com", "password123")
        val registerResp = client.post("http://localhost:$port/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(RegisterRequest.serializer(), registerReq))
        }
        assertEquals(HttpStatusCode.OK, registerResp.status)
        val tokenResp = Json.decodeFromString(TokenResponse.serializer(), registerResp.bodyAsText())
        assertNotNull(tokenResp.token)
        assertEquals("TestUser", transaction(db) { Users.selectAll().where { Users.id eq tokenResp.user_id }.single()[Users.username] })

        // --- Валидация токена ---
        val validateResp = client.get("http://localhost:$port/auth/validate") {
            header(HttpHeaders.Authorization, "Bearer ${tokenResp.token}")
        }
        assertEquals(HttpStatusCode.OK, validateResp.status)
        val validateBody = validateResp.bodyAsText()
        assertTrue(validateBody.contains("\"user_id\":${tokenResp.user_id}"))
    }

    @Test
    fun testLoginLogout() = runBlocking {
        // --- Создаём пользователя напрямую ---
        val userId = transaction(db) {
            Users.insert {
                it[username] = "LoginUser"
                it[email] = "login@example.com"
                it[passwordHash] = org.mindrot.jbcrypt.BCrypt.hashpw("mypassword", org.mindrot.jbcrypt.BCrypt.gensalt())
            } get Users.id
        }

        // --- Логин ---
        val loginReq = LoginRequest("login@example.com", "mypassword")
        val loginResp = client.post("http://localhost:$port/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(LoginRequest.serializer(), loginReq))
        }
        assertEquals(HttpStatusCode.OK, loginResp.status)
        val tokenResp = Json.decodeFromString(TokenResponse.serializer(), loginResp.bodyAsText())
        assertNotNull(tokenResp.token)

        // --- Логаут ---
        val logoutReq = LogoutRequest(tokenResp.token)
        val logoutResp = client.post("http://localhost:$port/auth/logout") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(LogoutRequest.serializer(), logoutReq))
        }
        assertEquals(HttpStatusCode.OK, logoutResp.status)

        // --- Проверяем, что токен удалён ---
        val validateResp = client.get("http://localhost:$port/auth/validate") {
            header(HttpHeaders.Authorization, "Bearer ${tokenResp.token}")
        }
        assertEquals(HttpStatusCode.Unauthorized, validateResp.status)
    }

    @Test
    fun testPasswordResetFlow() = runBlocking {
        // --- Создаём пользователя ---
        val userId = transaction(db) {
            Users.insert {
                it[username] = "ResetUser"
                it[email] = "reset@example.com"
                it[passwordHash] = org.mindrot.jbcrypt.BCrypt.hashpw("oldpass", org.mindrot.jbcrypt.BCrypt.gensalt())
            } get Users.id
        }

        // --- Запрос сброса ---
        val resetReq = ResetRequest("reset@example.com")
        val resetResp = client.post("http://localhost:$port/auth/reset/request") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(ResetRequest.serializer(), resetReq))
        }
        assertEquals(HttpStatusCode.OK, resetResp.status)

        // --- Подтверждение сброса ---
        val resetConfirmReq = ResetConfirmRequest("reset@example.com", "newpass123")
        val resetConfirmResp = client.post("http://localhost:$port/auth/reset/confirm") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(ResetConfirmRequest.serializer(), resetConfirmReq))
        }
        assertEquals(HttpStatusCode.OK, resetConfirmResp.status)
        val tokenResp = Json.decodeFromString(TokenResponse.serializer(), resetConfirmResp.bodyAsText())
        assertNotNull(tokenResp.token)

        // --- Проверка нового пароля через логин ---
        val loginReq = LoginRequest("reset@example.com", "newpass123")
        val loginResp = client.post("http://localhost:$port/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(LoginRequest.serializer(), loginReq))
        }
        assertEquals(HttpStatusCode.OK, loginResp.status)
    }
}
