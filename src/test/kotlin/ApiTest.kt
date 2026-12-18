import io.ktor.client.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.websocket.*
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.util.UUID
import kotlin.test.*

class ApiTest {
    private val name = "test_" + UUID.randomUUID().toString().replace("-", "")
    private val credentials = """{"login":"$name","password":"test-pass"}"""

    private suspend fun HttpClient.signIn(data: String): String {
        val response = post("/login") {
            contentType(ContentType.Application.Json)
            setBody(data)
        }
        assertEquals(200, response.status.value)
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend fun HttpClient.register(data: String = credentials): String {
        val response = post("/register") {
            contentType(ContentType.Application.Json)
            setBody(data)
        }
        assertEquals(201, response.status.value)
        return signIn(data)
    }

    @Test
    fun crud() = testApplication {
        application(io.ktor.server.application.Application::module)
        val token = client.register()
        val response = client.post("/tasks") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Read"}""")
        }
        assertEquals(201, response.status.value)
        val task = Json.decodeFromString<Task>(response.bodyAsText())
        val path = "/tasks/${task.id}"
        assertEquals(name, task.owner)
        assertEquals(204, client.put(path) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Read","done":true}""")
        }.status.value)
        val list = client.get("/tasks?done=true") { bearerAuth(token) }
        assertEquals(listOf(task.copy(done = true)), Json.decodeFromString<List<Task>>(list.bodyAsText()))
        assertEquals("[]", client.get("/tasks?done=false") { bearerAuth(token) }.bodyAsText())
        val admin = client.signIn("""{"login":"admin","password":"${System.getenv("ADMIN_PASSWORD")}"}""")
        assertEquals(200, client.get(path) { bearerAuth(admin) }.status.value)
        val other = client.register(credentials.replace(name, "b$name"))
        assertEquals(404, client.delete(path) { bearerAuth(other) }.status.value)
        assertEquals(204, client.delete(path) { bearerAuth(token) }.status.value)
        assertEquals(404, client.get(path) { bearerAuth(token) }.status.value)
    }

    @Test
    fun errors() = testApplication {
        application(io.ktor.server.application.Application::module)
        assertEquals(401, client.get("/tasks").status.value)
        val token = client.register()
        for (path in listOf("/tasks/abc", "/tasks/0", "/tasks?done=no")) {
            val response = client.get(path) { bearerAuth(token) }
            assertEquals(400, response.status.value)
            assertTrue(response.bodyAsText().contains("error"))
        }
        for (body in listOf("{", """{"title":" "}""")) {
            assertEquals(400, client.post("/tasks") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(body)
            }.status.value)
        }
    }

    @Test
    fun chat() = testApplication {
        application(io.ktor.server.application.Application::module)
        val token = client.register()
        val socket = createClient { install(WebSockets) }
        socket.webSocket(path = "/chat", request = { bearerAuth(token) }) {
            send("Hello")
            val reply = withTimeout(5000) { incoming.receive() as Frame.Text }
            assertEquals("$name: Hello", reply.readText())
        }
    }

    @Test
    fun docs() = testApplication {
        application(io.ktor.server.application.Application::module)
        assertEquals(200, client.get("/docs/index.html").status.value)
        assertTrue(client.get("/docs/openapi.json").bodyAsText().contains("/tasks"))
    }
}
