package auth

import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.http.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.metrics.micrometer.*
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.OpenTelemetry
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
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.Table
import org.mindrot.jbcrypt.BCrypt
import java.util.*
import java.time.Instant
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.common.AttributeKey



object Users : Table() {
    val id = integer("id").autoIncrement()
    val username = varchar("username", 50)
    val email = varchar("email", 100).uniqueIndex()
    val passwordHash = varchar("password_hash", 60)
    override val primaryKey = PrimaryKey(id)
}

object Tokens : Table() {
    val token = varchar("token", 36).uniqueIndex()
    val userId = integer("user_id") references Users.id
    val expiresAt = long("expires_at")
    override val primaryKey = PrimaryKey(token)
}

@Serializable
data class LoginRequest(val email: String, val password: String)

@Serializable
data class RegisterRequest(val username: String, val email: String, val password: String)

@Serializable
data class TokenResponse(val user_id: Int, val token: String, val expires_in: Long)

@Serializable
data class LogoutRequest(val token: String)

@Serializable
data class MessageResponse(val message: String)

@Serializable
data class ResetRequest(val email: String)

@Serializable
data class ResetConfirmRequest(val email: String, val new_password: String)

fun Application.authModule(db: Database? = null, dbUrl: String = "jdbc:sqlite:auth.db") {
    val database = db ?: Database.connect(dbUrl, driver = "org.sqlite.JDBC")

    transaction {
        SchemaUtils.create(Users, Tokens)
    }

    install(ContentNegotiation) { json() }

    val meterRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    install(MicrometerMetrics) {
        registry = meterRegistry
    }

    routing {
        get("/metrics") {
            call.respond(meterRegistry.scrape())
        }
        post("/auth/register") {
            val req = call.receive<RegisterRequest>()
            val hash = BCrypt.hashpw(req.password, BCrypt.gensalt())

            val userId = transaction {
                Users.insert {
                    it[username] = req.username
                    it[email] = req.email
                    it[passwordHash] = hash
                } get Users.id
            }

            val token = UUID.randomUUID().toString()
            val expiresAt = Instant.now().epochSecond + 3600
            transaction {
                Tokens.insert {
                    it[Tokens.token] = token
                    it[Tokens.userId] = userId
                    it[Tokens.expiresAt] = expiresAt
                }
            }

            call.respond(TokenResponse(user_id = userId, token = token, expires_in = 3600))
        }

        post("/auth/login") {
            val req = call.receive<LoginRequest>()
            val user = transaction {
                Users.selectAll()
                    .where { Users.email eq req.email }
                    .singleOrNull()
            }

            if (user == null || !BCrypt.checkpw(req.password, user[Users.passwordHash])) {
                call.respond(HttpStatusCode.Unauthorized, MessageResponse("Invalid credentials"))
                return@post
            }

            val token = UUID.randomUUID().toString()
            val expiresAt = Instant.now().epochSecond + 3600
            transaction {
                Tokens.insert {
                    it[Tokens.token] = token
                    it[Tokens.userId] = user[Users.id]
                    it[Tokens.expiresAt] = expiresAt
                }
            }

            call.respond(TokenResponse(user_id = user[Users.id], token = token, expires_in = 3600))
        }

        post("/auth/logout") {
            val req = call.receive<LogoutRequest>()
            transaction {
                Tokens.deleteWhere { Tokens.token eq req.token }
            }
            call.respond(MessageResponse("Logged out successfully"))
        }

        post("/auth/reset/request") {
            val req = call.receive<ResetRequest>()
            call.respond(MessageResponse("Reset code sent to ${req.email}"))
        }

        post("/auth/reset/confirm") {
            val req = call.receive<ResetConfirmRequest>()
            val user = transaction {
                Users
                    .selectAll()
                    .where { Users.email eq req.email }
                    .singleOrNull()
            }

            if (user == null) {
                call.respond(HttpStatusCode.NotFound, MessageResponse("User not found"))
                return@post
            }

            val hash = BCrypt.hashpw(req.new_password, BCrypt.gensalt())
            transaction {
                Users.update({ Users.id eq user[Users.id] }) {
                    it[passwordHash] = hash
                }
                Tokens.deleteWhere { Tokens.userId eq user[Users.id] }
            }

            val token = UUID.randomUUID().toString()
            val expiresAt = Instant.now().epochSecond + 3600
            transaction {
                Tokens.insert {
                    it[Tokens.token] = token
                    it[Tokens.userId] = user[Users.id]
                    it[Tokens.expiresAt] = expiresAt
                }
            }

            call.respond(TokenResponse(user_id = user[Users.id], token = token, expires_in = 3600))
        }

        get("/auth/validate") {
            val authHeader = call.request.header("Authorization")
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                call.respond(HttpStatusCode.Unauthorized, MessageResponse("Missing or invalid Authorization header"))
                return@get
            }

            val token = authHeader.removePrefix("Bearer ").trim()
            val tokenRow = transaction {
                Tokens
                    .selectAll()
                    .where { Tokens.token eq token }
                    .singleOrNull()
            }

            if (tokenRow == null || tokenRow[Tokens.expiresAt] < Instant.now().epochSecond) {
                call.respond(HttpStatusCode.Unauthorized, MessageResponse("Invalid or expired token"))
                return@get
            }

            val userId = tokenRow[Tokens.userId]
            call.respond(mapOf("user_id" to userId))
        }
    }
}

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

fun Application.configureTelemetryForKtor(serviceName: String = "service", otlpEndpoint: String = "http://jaeger:4317") {
    val openTelemetry = initOpenTelemetryGlobal(serviceName, otlpEndpoint)

    install(KtorServerTelemetry) {
        setOpenTelemetry(openTelemetry)
    }
}

fun main() {
    embeddedServer(Netty, host = "0.0.0.0", port = 8080) {
        configureTelemetryForKtor(serviceName = "auth-service", otlpEndpoint = "http://jaeger:4317")
        authModule()
    }.start(wait = true)
}
