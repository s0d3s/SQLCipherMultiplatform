package io.github.s0d3s.sqlcipher.room.sample

import androidx.room3.Room
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory

fun main() = runBlocking {
    val directory = createTempDirectory("room-sqlcipher-").toFile()
    try {
        verifyRoom(directory.resolve("notes.db").path) { path ->
            Room.databaseBuilder<NotesDatabase>(name = path, factory = NotesConstructor::initialize)
        }
        println("Encrypted Room CRUD, rollback, migration and rotation passed")
    } finally {
        check(directory.deleteRecursively())
    }
}
