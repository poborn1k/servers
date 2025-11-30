import auth.*
import dictionary.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import kotlin.test.*
import org.junit.jupiter.api.Test
import dictionary.AuthClient
import dictionary.module
import org.jetbrains.exposed.sql.*
import org.junit.jupiter.api.BeforeEach

class DictionaryE2ETest {
    lateinit var authDb: Database
    lateinit var dictDb: Database
    val dictionaryName = "TestDictionary"

    @BeforeEach
    fun setup() {
        authDb = Database.connect("jdbc:sqlite:auth.db", driver = "org.sqlite.JDBC")
        dictDb = Database.connect("jdbc:sqlite:dictionary.db", driver = "org.sqlite.JDBC")


        transaction {
            SchemaUtils.create(Users, Tokens)
            SchemaUtils.create(Dictionaries, Words)
        }
    }

    @Test
    fun testCreateDictionary() = testApplication {
        val fakeAuth = object : AuthClient("http://unused") {
            override suspend fun validateToken(token: String): Int? =
                if (token == "valid-token") 1 else null
        }

        application {
            module(db = authDb, authClient = fakeAuth)
        }

        val reqObj = CreateDictionaryRequest(
            name = dictionaryName,
            description = "Описание"
        )
        val reqJson = Json.encodeToString(CreateDictionaryRequest.serializer(), reqObj)

        val response = client.post("/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(reqJson)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val bodyText = response.bodyAsText()
        val createResp = Json.decodeFromString(CreateDictionaryResponse.serializer(), bodyText)
        assertTrue(createResp.dictionary_id > 0)
        assertEquals("Dictionary created", createResp.message)

        transaction(dictDb) {
            val row = Dictionaries.selectAll()
                .where { Dictionaries.id eq createResp.dictionary_id }
                .singleOrNull()
            assertNotNull(row, "Словарь не найден в БД")
            assertEquals(dictionaryName, row[Dictionaries.name])
            assertEquals("Описание", row[Dictionaries.description])
            assertEquals(1, row[Dictionaries.userId])
        }
    }

    @Test
    fun testAddWordToDictionary() = testApplication {
        val fakeAuth = object : AuthClient("http://unused") {
            override suspend fun validateToken(token: String): Int? =
                if (token == "valid-token") 1 else null
        }

        application {
            module(db = dictDb, authClient = fakeAuth)
        }

        val dictReqObj = CreateDictionaryRequest(
            name = "Тестовый словарь для слова",
            description = "Описание словаря"
        )
        val dictReqJson = Json.encodeToString(CreateDictionaryRequest.serializer(), dictReqObj)

        val dictResponse = client.post("/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(dictReqJson)
        }

        assertEquals(HttpStatusCode.OK, dictResponse.status)
        val dictBodyText = dictResponse.bodyAsText()
        val dictCreateResp = Json.decodeFromString(CreateDictionaryResponse.serializer(), dictBodyText)
        val dictionaryId = dictCreateResp.dictionary_id
        assertTrue(dictionaryId > 0)

        val wordReqObj = AddWordRequest(
            word = "Cat",
            translation = "Кот"
        )
        val wordReqJson = Json.encodeToString(AddWordRequest.serializer(), wordReqObj)

        val wordResponse = client.post("/dictionaries/$dictionaryId/words") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(wordReqJson)
        }

        assertEquals(HttpStatusCode.OK, wordResponse.status)
        val wordBodyText = wordResponse.bodyAsText()
        val wordResp = Json.decodeFromString(AddWordResponse.serializer(), wordBodyText)
        assertTrue(wordResp.word_id > 0)
        assertEquals("Word added", wordResp.message)

        transaction(dictDb) {
            val row = Words.selectAll()
                .where { Words.id eq wordResp.word_id }
                .singleOrNull()
            assertNotNull(row, "Слово не найдено в БД")
            assertEquals("Cat", row[Words.word])
            assertEquals("Кот", row[Words.translation])
            assertEquals(dictionaryId, row[Words.dictionaryId])
            assertEquals(0, row[Words.repetitions])
            assertEquals(1, row[Words.intervalDays])
        }
    }

    @Test
    fun testDeleteDictionary() = testApplication {
        val fakeAuth = object : AuthClient("http://unused") {
            override suspend fun validateToken(token: String): Int? =
                if (token == "valid-token") 1 else null
        }

        application {
            module(db = dictDb, authClient = fakeAuth)
        }

        val dictReqObj = CreateDictionaryRequest(
            name = "Словарь для удаления",
            description = "Описание словаря"
        )
        val dictReqJson = Json.encodeToString(CreateDictionaryRequest.serializer(), dictReqObj)

        val dictResponse = client.post("/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(dictReqJson)
        }

        assertEquals(HttpStatusCode.OK, dictResponse.status)
        val dictBodyText = dictResponse.bodyAsText()
        val dictCreateResp = Json.decodeFromString(CreateDictionaryResponse.serializer(), dictBodyText)
        val dictionaryId = dictCreateResp.dictionary_id
        assertTrue(dictionaryId > 0)

        val deleteResponse = client.delete("/dictionaries/$dictionaryId") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
        }

        assertEquals(HttpStatusCode.OK, deleteResponse.status)
        val deleteBodyText = deleteResponse.bodyAsText()
        val deleteMessage = Json.decodeFromString(SimpleMessage.serializer(), deleteBodyText)
        assertEquals("Dictionary deleted", deleteMessage.message)

        transaction(dictDb) {
            val dictRow = Dictionaries.selectAll().where { Dictionaries.id eq dictionaryId }
                .singleOrNull()
            assertNull(dictRow, "Словарь всё ещё есть в БД после удаления")

            val wordsRow = Words.selectAll().where { Words.dictionaryId eq dictionaryId }
                .toList()
            assertTrue(wordsRow.isEmpty(), "Слова из словаря не удалились")
        }
    }

    @Test
    fun testStartSessionWithThreeWords() = testApplication {
        val fakeAuth = object : AuthClient("http://unused") {
            override suspend fun validateToken(token: String): Int? =
                if (token == "valid-token") 1 else null
        }

        application {
            module(db = dictDb, authClient = fakeAuth)
        }

        val dictReqObj = CreateDictionaryRequest(
            name = "Словарь для сессии",
            description = "Описание"
        )
        val dictReqJson = Json.encodeToString(CreateDictionaryRequest.serializer(), dictReqObj)

        val dictResponse = client.post("/dictionaries") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
            contentType(ContentType.Application.Json)
            setBody(dictReqJson)
        }

        assertEquals(HttpStatusCode.OK, dictResponse.status)
        val dictBodyText = dictResponse.bodyAsText()
        val dictCreateResp = Json.decodeFromString(CreateDictionaryResponse.serializer(), dictBodyText)
        val dictionaryId = dictCreateResp.dictionary_id
        assertTrue(dictionaryId > 0)

        val words = listOf(
            AddWordRequest("Cat", "Кот"),
            AddWordRequest("Dog", "Собака"),
            AddWordRequest("Bird", "Птица")
        )

        words.forEach { wordReq ->
            val wordReqJson = Json.encodeToString(AddWordRequest.serializer(), wordReq)
            val wordResponse = client.post("/dictionaries/$dictionaryId/words") {
                header(HttpHeaders.Authorization, "Bearer valid-token")
                contentType(ContentType.Application.Json)
                setBody(wordReqJson)
            }
            assertEquals(HttpStatusCode.OK, wordResponse.status)
        }

        val sessionResponse = client.post("/dictionaries/$dictionaryId:start_session") {
            header(HttpHeaders.Authorization, "Bearer valid-token")
        }

        assertEquals(HttpStatusCode.OK, sessionResponse.status)
        val sessionBodyText = sessionResponse.bodyAsText()
        val sessionResp = Json.decodeFromString(StartSessionResponse.serializer(), sessionBodyText)

        assertEquals(3, sessionResp.words.size, "В сессии должно быть 3 слова")

        val sessionWords = sessionResp.words.map { it.word to it.translation }.toSet()
        val expectedWords = setOf(
            "Cat" to "Кот",
            "Dog" to "Собака",
            "Bird" to "Птица"
        )
        assertEquals(expectedWords, sessionWords)
    }
}