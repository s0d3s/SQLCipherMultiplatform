package io.github.s0d3s.sqlcipher.room.sample

import android.system.Os
import android.system.OsConstants
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.UUID

class RoomTest {
    @Test
    fun encryptedRoomLifecycle() = runBlocking {
        InstrumentationRegistry.getArguments().getString("expectedPageSize")?.let { expected ->
            assertEquals("Android process page size", expected.toLong(), Os.sysconf(OsConstants._SC_PAGESIZE))
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SqlCipherDatabaseFactory.initialize(context)
        val directory = File(context.cacheDir, UUID.randomUUID().toString())
        check(directory.mkdir())
        try {
            verifyRoom(directory.resolve("notes.db").path) { path ->
                Room.databaseBuilder<NotesDatabase>(context, path, NotesConstructor::initialize)
            }
        } finally {
            check(directory.deleteRecursively())
        }
    }
}
