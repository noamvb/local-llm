package com.noamv.localllm.history

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.AssistantTerminalResult
import com.noamv.localllm.contract.v2.AssistantTerminalStatus
import com.noamv.localllm.contract.v2.HistoryQuery
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AssistantHistoryDatabaseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: AssistantDatabase? = null

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun testSecondTurnKeepsTheFirst() = runTest {
        val repository = inMemoryRepository()

        repository.record("thread", "com.example.cannsheet", "turn-1", "Question 1", 1000L)
        repository.record("thread", "com.example.cannsheet", "turn-2", "Question 2", 2000L)

        val page = repository.getHistoryPage(HistoryQuery(threadId = "thread"), clientFilter = "com.example.cannsheet")
        assertEquals(listOf("Question 1", "Question 2"), page.turns.map { it.question })
        assertEquals(2, page.threads.single().turnCount)
    }

    @Test
    fun testSameThreadIdIsSeparatePerClient() = runTest {
        val repository = inMemoryRepository()

        repository.record("shared", "com.example.cannsheet", "turn-c", "Cannsheet Q", 1000L)
        repository.record("shared", "com.example.poopschedule", "turn-p", "Poop Q", 2000L)

        for ((client, question) in listOf("com.example.cannsheet" to "Cannsheet Q", "com.example.poopschedule" to "Poop Q")) {
            val thread = repository.getHistoryPage(HistoryQuery(threadId = "shared"), clientFilter = client)
            assertEquals(listOf(question), thread.turns.map { it.question })
            assertEquals(question, thread.threads.single().title)
            assertEquals(1, thread.threads.single().turnCount)

            val list = repository.getHistoryPage(HistoryQuery(), clientFilter = client)
            assertEquals(listOf(question), list.threads.map { it.title })
        }

        assertTrue(repository.deleteThread("com.example.cannsheet", "shared"))
        val kept = repository.getHistoryPage(HistoryQuery(threadId = "shared"), clientFilter = "com.example.poopschedule")
        assertEquals(listOf("Poop Q"), kept.turns.map { it.question })
    }

    @Test
    fun testUpgradeFromVersion1KeepsRowsAndTurnIds() = runTest {
        val file = context.getDatabasePath("upgrade.db")
        createVersion1(file)

        val db = Room.databaseBuilder(context, AssistantDatabase::class.java, file.name).build()
        database = db
        val repository = AssistantHistoryRepository(db.historyDao())

        suspend fun turnsOf(client: String, threadId: String) =
            repository.getHistoryPage(HistoryQuery(threadId = threadId), clientFilter = client)
                .turns.map { it.historyId to it.question }

        assertEquals(listOf(7L to "Old Cannsheet Q"), turnsOf("com.example.cannsheet", "old-c"))
        assertEquals(listOf(9L to "Old Poop Q"), turnsOf("com.example.poopschedule", "old-p"))
        assertEquals(2, db.openHelper.readableDatabase.version)

        val added = repository.record("old-c", "com.example.cannsheet", "turn-new", "New Q", 3000L)

        assertEquals(
            listOf(7L to "Old Cannsheet Q", added to "New Q"),
            turnsOf("com.example.cannsheet", "old-c"),
        )
        assertEquals(listOf(9L to "Old Poop Q"), turnsOf("com.example.poopschedule", "old-p"))
    }

    private fun inMemoryRepository(): AssistantHistoryRepository {
        val db = Room.inMemoryDatabaseBuilder(context, AssistantDatabase::class.java).build()
        database = db
        return AssistantHistoryRepository(db.historyDao())
    }

    private suspend fun AssistantHistoryRepository.record(
        threadId: String,
        client: String,
        turnId: String,
        question: String,
        timestamp: Long,
    ): Long = recordTurn(
        threadId = threadId,
        turnId = turnId,
        initiatingClient = client,
        question = question,
        result = AssistantTerminalResult(status = AssistantTerminalStatus.VALIDATED, finalOrEscapedText = "OK"),
        citedFacts = emptyList(),
        sources = listOf(AppSource.CANNSHEET),
        period = null,
        asOfTime = timestamp,
        modelVersion = null,
        timestamp = timestamp,
    )

    private fun createVersion1(file: File) {
        val schema = Json.parseToJsonElement(
            File("schemas/com.noamv.localllm.history.AssistantDatabase/1.json").readText(),
        ).jsonObject.getValue("database").jsonObject

        fun JsonObject.sql(tableName: String) =
            getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName)

        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema.getValue("entities").jsonArray.map { it.jsonObject }.forEach { entity ->
                val tableName = entity.getValue("tableName").jsonPrimitive.content
                db.execSQL(entity.sql(tableName))
                entity.getValue("indices").jsonArray.forEach { db.execSQL(it.jsonObject.sql(tableName)) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }

            listOf(
                Triple("old-c", "com.example.cannsheet", 7L to "Old Cannsheet Q"),
                Triple("old-p", "com.example.poopschedule", 9L to "Old Poop Q"),
            ).forEach { (threadId, client, turn) ->
                val (historyId, question) = turn
                db.execSQL(
                    "INSERT INTO conversation_threads VALUES (?, ?, ?, 1000, 1000, 1, 0)",
                    arrayOf<Any>(threadId, client, question),
                )
                db.execSQL(
                    "INSERT INTO assistant_turns VALUES (?, ?, ?, ?, 1000, ?, 'VALIDATED', 'OK', " +
                        "'[]', '[]', '[]', NULL, 1000, NULL, 1, '[]', 0)",
                    arrayOf<Any>(historyId, threadId, "turn-$threadId", client, question),
                )
            }
            db.version = 1
        }
    }
}
