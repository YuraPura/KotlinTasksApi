import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import java.util.concurrent.ConcurrentHashMap

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    embeddedServer(Netty, port = port, module = Application::module).start(wait = true)
}

@Serializable
data class TaskInput(val title: String, val done: Boolean = false)

suspend fun ApplicationCall.taskInput(): TaskInput {
    val body = receive<TaskInput>()
    require(body.title.trim().length in 1..150)
    return body.copy(title = body.title.trim())
}

fun ApplicationCall.taskId() = parameters["id"]?.toIntOrNull()?.takeIf { it > 0 }
    ?: throw IllegalArgumentException()

fun Application.module() {
    setupDatabase()
    install(ContentNegotiation) { json() }
    install(CallLogging)
    install(WebSockets) { maxFrameSize = 4096 }
    install(StatusPages) {
        exception<IllegalArgumentException> { call, _ -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid input")) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid input")) }
        exception<Throwable> { call, cause ->
            if (cause is java.util.concurrent.CancellationException) throw cause
            call.application.log.error("Request failed", cause)
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to "Server error"))
        }
        status(HttpStatusCode.BadRequest, HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed,
            HttpStatusCode.UnsupportedMediaType) { call, status ->
            call.respond(status, mapOf("error" to status.description))
        }
    }
    configureAuth()
    val chat = ConcurrentHashMap.newKeySet<DefaultWebSocketServerSession>()
    routing {
        get("/") { call.respondRedirect("/docs") }
        staticResources("/docs", "docs")
        authRoutes()
        authenticate {
            webSocket("/chat") {
                val name = call.login()
                chat.add(this)
                try {
                    for (frame in incoming) {
                        if (frame is Frame.Text) {
                            val message = "$name: ${frame.readText()}"
                            for (client in chat) client.outgoing.trySend(Frame.Text(message))
                        }
                    }
                } finally {
                    chat.remove(this)
                }
            }
            route("/tasks") {
                get {
                    val name = call.login()
                    val done = call.request.queryParameters["done"]?.let {
                        it.toBooleanStrictOrNull() ?: throw IllegalArgumentException()
                    }
                    val tasks = transaction {
                        val query = Tasks.selectAll().where { visibleTo(name) }
                        if (done != null) query.andWhere { Tasks.done eq done }
                        query.orderBy(Tasks.id).map { it.toTask() }
                    }
                    call.respond(tasks)
                }
                post {
                    val name = call.login()
                    val body = call.taskInput()
                    val task = transaction {
                        val id = Tasks.insert {
                            it[title] = body.title
                            it[done] = body.done
                            it[owner] = name
                        }[Tasks.id]
                        Task(id, body.title, body.done, name)
                    }
                    call.respond(HttpStatusCode.Created, task)
                }
                get("/{id}") {
                    val id = call.taskId()
                    val name = call.login()
                    val task = transaction {
                        Tasks.selectAll().where { (Tasks.id eq id) and visibleTo(name) }.singleOrNull()?.toTask()
                    }
                    if (task == null) call.respond(HttpStatusCode.NotFound) else call.respond(task)
                }
                put("/{id}") {
                    val id = call.taskId()
                    val name = call.login()
                    val body = call.taskInput()
                    val count = transaction {
                        Tasks.update({ (Tasks.id eq id) and visibleTo(name) }) {
                            it[title] = body.title
                            it[done] = body.done
                        }
                    }
                    call.respond(if (count == 0) HttpStatusCode.NotFound else HttpStatusCode.NoContent)
                }
                delete("/{id}") {
                    val id = call.taskId()
                    val name = call.login()
                    val count = transaction {
                        Tasks.deleteWhere { with(SqlExpressionBuilder) { (Tasks.id eq id) and visibleTo(name) } }
                    }
                    call.respond(if (count == 0) HttpStatusCode.NotFound else HttpStatusCode.NoContent)
                }
            }
        }
    }
}
