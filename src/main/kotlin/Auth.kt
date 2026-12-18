import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.mindrot.jbcrypt.BCrypt
import java.util.Date

@Serializable
data class Credentials(val login: String, val password: String)

private val algorithm = Algorithm.HMAC256(
    System.getenv("JWT_SECRET")?.takeIf { it.length >= 32 } ?: error("Set JWT_SECRET (32+ characters)")
)

fun Application.configureAuth() {
    install(Authentication) {
        jwt {
            verifier(JWT.require(algorithm).withIssuer("tasks").build())
            validate { credential ->
                if (credential.payload.subject != null) JWTPrincipal(credential.payload) else null
            }
            challenge { _, _ -> call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Invalid token")) }
        }
    }
}

fun Route.authRoutes() {
    post("/register") {
        val user = call.receive<Credentials>()
        require(user.login.matches(Regex("[a-zA-Z0-9_]{3,40}")))
        require(user.password.toByteArray().size in 8..72)
        if (!addUser(user.login, user.password)) {
            return@post call.respond(HttpStatusCode.Conflict, mapOf("error" to "Login taken"))
        }
        call.respond(HttpStatusCode.Created, mapOf("login" to user.login))
    }
    post("/login") {
        val user = call.receive<Credentials>()
        val hash = passwordHash(user.login)
        if (hash == null || user.password.toByteArray().size !in 8..72 || !BCrypt.checkpw(user.password, hash)) {
            return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Invalid credentials"))
        }
        val role = if (user.login == "admin") "admin" else "user"
        val token = JWT.create().withIssuer("tasks").withSubject(user.login)
            .withClaim("role", role).withExpiresAt(Date(System.currentTimeMillis() + 3600000))
            .sign(algorithm)
        call.respond(mapOf("token" to token, "role" to role))
    }
}

fun ApplicationCall.login() = principal<JWTPrincipal>()!!.payload.subject!!
