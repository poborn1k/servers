package dictionary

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
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.selectAll
import org.junit.jupiter.api.*
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DictionaryIntegrationTest {

    private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    private lateinit var client: HttpClient
    private lateinit var db: Database
    private val port = 8081

    @BeforeAll
    fun setup() {
        db = Database.connect("jdbc:sqlite:integration_test.db", driver = "org.sqlite.JDBC")
        transaction(db) {
            SchemaUtils.create(Dictionaries, Words)
        }

        server = embeddedServer(Netty, port = port) {
            module(
                db = db,
                authClient = object : AuthClient("http://unused") {
                    override suspend fun validateToken(token: String): Int? =
                        if (token == "valid-token") 1 else null
                }
            )
        }.start()

        client = HttpClient(CIO) {
            install(ContentNegotiation) {
                json()
            }
        }
    }

    @Test
    fun testCreateDictionaryIntegration() = runBlocking {
        val reqObj = CreateDictionaryRequest("Integration Dictionary", "Описание интеграции")
        val response = client.post("http://localhost:$port/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(CreateDictionaryRequest.serializer(), reqObj))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val bodyText = response.bodyAsText()
        val createResp = Json.decodeFromString(CreateDictionaryResponse.serializer(), bodyText)
        assertTrue(createResp.dictionary_id > 0)

        transaction(db) {
            val row = Dictionaries.selectAll().where { Dictionaries.id eq createResp.dictionary_id }
                .singleOrNull()
            assertNotNull(row)
            assertEquals("Integration Dictionary", row[Dictionaries.name])
        }
    }

    @Test
    fun testAddWordIntegration() = runBlocking {
        val dictResp = client.post("http://localhost:$port/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(CreateDictionaryRequest.serializer(), CreateDictionaryRequest("Words Dict", null)))
        }
        val dictId = Json.decodeFromString(CreateDictionaryResponse.serializer(), dictResp.bodyAsText()).dictionary_id

        val wordReq = AddWordRequest("House", "Дом")
        val wordResp = client.post("http://localhost:$port/dictionaries/$dictId/words") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(AddWordRequest.serializer(), wordReq))
        }

        assertEquals(HttpStatusCode.OK, wordResp.status)
        val wordBody = Json.decodeFromString(AddWordResponse.serializer(), wordResp.bodyAsText())
        assertTrue(wordBody.word_id > 0)

        transaction(db) {
            val row = Words.selectAll().where { Words.id eq wordBody.word_id }
                .singleOrNull()
            assertNotNull(row)
            assertEquals("House", row[Words.word])
            assertEquals("Дом", row[Words.translation])
        }
    }
}
