package dictionary

import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.request.*
import io.ktor.http.*
import io.ktor.server.metrics.micrometer.*
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter
import io.opentelemetry.instrumentation.ktor.v3_0.KtorServerTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor

import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import java.time.Instant
import kotlinx.serialization.json.Json

object Dictionaries : Table() {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id")
    val name = varchar("name", 200)
    val description = varchar("description", 1000).nullable()
    override val primaryKey = PrimaryKey(id)
}

object Words : Table() {
    val id = integer("id").autoIncrement()
    val dictionaryId = integer("dictionary_id") references Dictionaries.id
    val word = varchar("word", 200)
    val translation = varchar("translation", 1000)
    val nextReviewAt = long("next_review_at")
    val intervalDays = integer("interval_days").default(1)
    val repetitions = integer("repetitions").default(0)
    override val primaryKey = PrimaryKey(id)
}


@Serializable
data class CreateDictionaryRequest(val name: String, val description: String? = null)

@Serializable
data class CreateDictionaryResponse(val message: String, val dictionary_id: Int)

@Serializable
data class SimpleMessage(val message: String)

@Serializable
data class AddWordRequest(val word: String, val translation: String)

@Serializable
data class AddWordResponse(val word_id: Int, val message: String)

@Serializable
data class WordForSession(val word_id: Int, val word: String, val translation: String)

@Serializable
data class StartSessionResponse(val words: List<WordForSession>)

fun initOpenTelemetryGlobal(serviceName: String, otlpEndpoint: String): OpenTelemetry {
    val resource = Resource.getDefault().merge(
        Resource.create(
            Attributes.of(
                AttributeKey.stringKey("service.name"),
                serviceName
            )
        )
    )

    val tracerProvider = SdkTracerProvider.builder()
        .setResource(resource)
        .addSpanProcessor(
            BatchSpanProcessor.builder(
                OtlpGrpcSpanExporter.builder()
                    .setEndpoint(otlpEndpoint)
                    .build()
            ).build()
        )
        .build()

    return OpenTelemetrySdk.builder()
        .setTracerProvider(tracerProvider)
        .setPropagators(
            ContextPropagators.create(W3CTraceContextPropagator.getInstance())
        )
        .buildAndRegisterGlobal()
}

open class AuthClient(val baseUrl: String) {
    private val client = HttpClient(CIO)

    open suspend fun validateToken(token: String): Int? {
        return try {
            val resp: HttpResponse = client.get("$baseUrl/auth/validate") {
                header(HttpHeaders.Authorization, "Bearer $token")
                accept(ContentType.Application.Json)
            }

            if (resp.status == HttpStatusCode.OK) {
                val text = resp.bodyAsText()
                val body = Json.decodeFromString<TokenValidationResponse>(text)
                body.user_id
            } else {
                null
            }
        } catch (e: Exception) {
            println("Auth validation error: ${e.message}")
            null
        }
    }

    @Serializable
    data class TokenValidationResponse(val user_id: Int)
}

fun Application.module(
    db: Database? = null,
    authClient: AuthClient? = null
) {
    val database = db ?: Database.connect(
        url = "jdbc:sqlite:dictionary.db",
        driver = "org.sqlite.JDBC"
    )

    transaction(database) {
        SchemaUtils.create(Dictionaries, Words)
    }

    val auth = authClient ?: AuthClient("http://localhost:8080")

    install(ContentNegotiation) {
        json()
    }

    // 2) Micrometer + Prometheus метрики
    val meterRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    install(MicrometerMetrics) {
        registry = meterRegistry
        // Можно добавить meterBinders: JvmMemory, GC, CPU и др. — по необходимости
        // meterBinders = listOf(JvmMemoryMetrics(), JvmGcMetrics(), ProcessorMetrics(), ...)
    }

    routing {
        get("/metrics") {
            call.respond(meterRegistry.scrape())
        }
        post("/dictionaries") {
            val authHeader = call.request.headers["Authorization"]
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("No token"))
                return@post
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val userId = auth.validateToken(token)
            if (userId == null) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("Invalid token"))
                return@post
            }

            val req = call.receive<CreateDictionaryRequest>()
            val dictId = transaction {
                Dictionaries.insert {
                    it[Dictionaries.userId] = userId
                    it[Dictionaries.name] = req.name
                    it[Dictionaries.description] = req.description
                } get Dictionaries.id
            }

            call.respond(CreateDictionaryResponse("Dictionary created", dictId))
        }

        delete("/dictionaries/{dictionary_id}") {
            val authHeader = call.request.headers["Authorization"]
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("No token"))
                return@delete
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val userId = auth.validateToken(token)
            if (userId == null) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("Invalid token"))
                return@delete
            }

            val dictId = call.parameters["dictionary_id"]?.toIntOrNull()
            if (dictId == null) {
                call.respond(HttpStatusCode.BadRequest, SimpleMessage("Invalid dict id"))
                return@delete
            }

            val dict = transaction {
                Dictionaries.selectAll()
                    .where { (Dictionaries.id eq dictId) and (Dictionaries.userId eq userId) }
                    .singleOrNull()
            }

            if (dict == null) {
                call.respond(HttpStatusCode.NotFound, SimpleMessage("Dictionary not found"))
                return@delete
            }

            transaction {
                Words.deleteWhere { Words.dictionaryId eq dictId }
                Dictionaries.deleteWhere { Dictionaries.id eq dictId }
            }

            call.respond(SimpleMessage("Dictionary deleted"))
        }

        post("/dictionaries/{dictionary_id}/words") {
            val authHeader = call.request.headers["Authorization"]
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("No token"))
                return@post
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val userId = auth.validateToken(token)
            if (userId == null) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("Invalid token"))
                return@post
            }

            val dictId = call.parameters["dictionary_id"]?.toIntOrNull()
            if (dictId == null) {
                call.respond(HttpStatusCode.BadRequest, SimpleMessage("Invalid dict id"))
                return@post
            }

            val dict = transaction {
                Dictionaries.selectAll()
                    .where { (Dictionaries.id eq dictId) and (Dictionaries.userId eq userId) }
                    .singleOrNull()
            }

            if (dict == null) {
                call.respond(HttpStatusCode.NotFound, SimpleMessage("Dictionary not found"))
                return@post
            }

            val req = call.receive<AddWordRequest>()
            val now = Instant.now().epochSecond
            val wordId = transaction {
                Words.insert {
                    it[Words.dictionaryId] = dictId
                    it[Words.word] = req.word
                    it[Words.translation] = req.translation
                    it[Words.nextReviewAt] = now
                    it[Words.intervalDays] = 1
                    it[Words.repetitions] = 0
                } get Words.id
            }

            call.respond(AddWordResponse(word_id = wordId, message = "Word added"))
        }

        delete("/dictionaries/{dictionary_id}/words/{word_id}") {
            val authHeader = call.request.headers["Authorization"]
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("No token"))
                return@delete
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val userId = auth.validateToken(token)
            if (userId == null) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("Invalid token"))
                return@delete
            }

            val dictId = call.parameters["dictionary_id"]?.toIntOrNull()
            if (dictId == null) {
                call.respond(HttpStatusCode.BadRequest, SimpleMessage("Invalid dict id"))
                return@delete
            }

            val wordId = call.parameters["word_id"]?.toIntOrNull()
            if (wordId == null) {
                call.respond(HttpStatusCode.BadRequest, SimpleMessage("Invalid word id"))
                return@delete
            }

            val dict = transaction {
                Dictionaries.selectAll()
                    .where { (Dictionaries.id eq dictId) and (Dictionaries.userId eq userId) }
                    .singleOrNull()
            }

            if (dict == null) {
                call.respond(HttpStatusCode.NotFound, SimpleMessage("Dictionary not found"))
                return@delete
            }

            val wordRow = transaction {
                Words.selectAll()
                    .where { (Words.id eq wordId) and (Words.dictionaryId eq dictId) }
                    .singleOrNull()
            }

            if (wordRow == null) {
                call.respond(HttpStatusCode.NotFound, SimpleMessage("Word not found"))
                return@delete
            }

            transaction {
                Words.deleteWhere { (Words.id eq wordId) and (Words.dictionaryId eq dictId) }
            }

            call.respond(SimpleMessage("Word deleted"))
        }

        post("/dictionaries/{dictionary_id}:start_session") {
            val authHeader = call.request.headers["Authorization"]
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("No token"))
                return@post
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val userId = auth.validateToken(token)
            if (userId == null) {
                call.respond(HttpStatusCode.Unauthorized, SimpleMessage("Invalid token"))
                return@post
            }

            val dictId = call.parameters["dictionary_id"]?.toIntOrNull()
            if (dictId == null) {
                call.respond(HttpStatusCode.BadRequest, SimpleMessage("Invalid dict id"))
                return@post
            }

            val dict = transaction {
                Dictionaries.selectAll()
                    .where { (Dictionaries.id eq dictId) and (Dictionaries.userId eq userId) }
                    .singleOrNull()
            }

            if (dict == null) {
                call.respond(HttpStatusCode.NotFound, SimpleMessage("Dictionary not found"))
                return@post
            }

            val now = Instant.now().epochSecond
            val countParam = call.request.queryParameters["count"]?.toIntOrNull() ?: 10

            val rows = transaction {
                Words.selectAll()
                    .where { (Words.dictionaryId eq dictId) and (Words.nextReviewAt lessEq now) }
                    .orderBy(Words.nextReviewAt to SortOrder.ASC)
                    .limit(countParam)
                    .toList()
            }

            val responseWords = rows.map {
                WordForSession(
                    word_id = it[Words.id],
                    word = it[Words.word],
                    translation = it[Words.translation]
                )
            }

            call.respond(StartSessionResponse(words = responseWords))
        }
    }
}

fun Application.configureTelemetryForKtor(serviceName: String = "service", otlpEndpoint: String = "http://jaeger:4317") {
    val openTelemetry = initOpenTelemetryGlobal(serviceName, otlpEndpoint)

    install(KtorServerTelemetry) {
        setOpenTelemetry(openTelemetry)
    }
}

fun main() {
    embeddedServer(Netty, host = "0.0.0.0", port = 8090) {
        configureTelemetryForKtor(serviceName = "dictionary-service", otlpEndpoint = "http://jaeger:4317")

        module()
    }.start(wait = true)
}
