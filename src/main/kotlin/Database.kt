import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.mindrot.jbcrypt.BCrypt

@Serializable
data class Task(val id: Int, val title: String, val done: Boolean, val owner: String)

object Users : Table("users") {
    val login = varchar("login", 40)
    val hash = varchar("hash", 100)
    override val primaryKey = PrimaryKey(login)
}

object Tasks : Table("tasks") {
    val id = integer("id").autoIncrement()
    val title = varchar("title", 150)
    val done = bool("done")
    val owner = varchar("owner", 40).references(Users.login)
    override val primaryKey = PrimaryKey(id)
}

fun setupDatabase() {
    Database.connect(
        System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5432/tasks",
        user = System.getenv("DB_USER") ?: "postgres",
        password = System.getenv("DB_PASSWORD") ?: error("Set DB_PASSWORD")
    )
    transaction { SchemaUtils.create(Users, Tasks) }
    val password = System.getenv("ADMIN_PASSWORD") ?: error("Set ADMIN_PASSWORD")
    require(password.toByteArray().size in 8..72)
    if (passwordHash("admin") == null) addUser("admin", password)
}

fun passwordHash(name: String) = transaction {
    Users.selectAll().where { Users.login eq name }.singleOrNull()?.get(Users.hash)
}

fun addUser(name: String, password: String): Boolean {
    val encrypted = BCrypt.hashpw(password, BCrypt.gensalt())
    return transaction {
        Users.insertIgnore {
            it[login] = name
            it[hash] = encrypted
        }.insertedCount == 1
    }
}

fun ResultRow.toTask() = Task(this[Tasks.id], this[Tasks.title], this[Tasks.done], this[Tasks.owner])

fun visibleTo(name: String): Op<Boolean> = with(SqlExpressionBuilder) {
    if (name == "admin") Op.TRUE else Tasks.owner eq name
}
