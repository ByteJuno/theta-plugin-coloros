package io.github.bytejuno.theta.plugin.coloros

import android.database.Cursor
import io.github.bytejuno.theta.plugin.coloros.hook.ColorOsAiMemoryHook
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryBridgeClient
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryQueryEngine as Engine
import io.github.bytejuno.theta.plugin.coloros.memory.ReadOnlyQueryDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class MemoryQueryTest {
    @Test fun contentCommandRoundTripsPunctuationAndUnicode() {
        val query = "闪记: a'b\n{50%}"
        val payload = JSONObject().put("query", query).toString()
        val cmd = ColorOsMemoryBridgeClient.buildContentCallCommand(Engine.OP_SEARCH_MEMORIES, payload)
        assertFalse(cmd.contains("闪记"))
        val encoded = cmd.substringAfter("payload:s:").substringBefore("'")
        assertEquals(query, ColorOsAiMemoryHook.decodePayload(encoded)!!.getString("query"))
        assertEquals(query, ColorOsAiMemoryHook.decodePayload(payload)!!.getString("query"))
        assertNull(ColorOsAiMemoryHook.decodePayload("b64.!!"))
    }

    private fun names(vararg rows: String): Cursor {
        var pos = -1
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Cursor::class.java)) { _, method, _ ->
            when (method.name) {
                "moveToNext" -> ++pos < rows.size
                "getColumnIndex" -> 0
                "getString" -> rows[pos]
                "getColumnCount" -> 1
                "close" -> null
                else -> error(method.name)
            }
        } as Cursor
    }

    @Test fun actualColumnsAndParametersAreUsedWithoutReturningDeletedOrUnknownFields() {
        var sql = ""
        var params = emptyList<String>()
        val db = ReadOnlyQueryDatabase { query, args ->
            when {
                "sqlite_master" in query -> names("memories", "attachments")
                query.startsWith("PRAGMA") && "attachments" in query -> names("associate_memory_id", "ocr_text", "path")
                query.startsWith("PRAGMA") -> names("memory_id", "created_time", "data_text", "data_abstract",
                    "deleted", "recycle_time", "memory_type", "private_column")
                else -> { sql = query; params = args.orEmpty().toList(); names() }
            }
        }
        val payload = JSONObject().put("query", "a%_").put("memory_type", "bill")
        assertTrue(JSONObject(Engine.execute(db, Engine.OP_SEARCH_MEMORIES, payload)).getBoolean("ok"))
        for (field in listOf("data_text", "data_abstract", "created_time", "deleted", "recycle_time", "ocr_text")) {
            assertTrue(sql, field in sql)
        }
        assertFalse("private_column" in sql || "path" in sql)
        assertEquals(listOf("bill", "%a\\%\\_%", "%a\\%\\_%", "%a\\%\\_%"), params)
        assertEquals(sql.count { it == '?' }, params.size)
        Engine.execute(db, Engine.OP_GET_MEMORY, JSONObject().put("memory_id", "123"))
        assertTrue("deleted" in sql && "recycle_time" in sql && "private_column" !in sql)
        assertEquals(listOf("123"), params)
    }

    @Test fun unsupportedFiltersNeverReturnUnfilteredResults() {
        val db = ReadOnlyQueryDatabase { sql, _ ->
            when {
                "sqlite_master" in sql -> names("memories", "places")
                sql.startsWith("PRAGMA") -> names("id")
                else -> throw AssertionError(sql)
            }
        }
        for (op in listOf(Engine.OP_SEARCH_MEMORIES, Engine.OP_RECENT_MEMORIES, Engine.OP_SEARCH_PLACES)) {
            val result = Engine.execute(db, op, JSONObject().put("query", "keyword"))
            assertEquals("UNSUPPORTED_FILTER", JSONObject(result).getString("code"))
        }
        assertFalse(Engine.validRequest(Engine.OP_SEARCH_MEMORIES, JSONObject().put("query", 1)))
        assertFalse(Engine.validRequest(Engine.OP_GET_MEMORY, JSONObject()))
    }

    @Test fun roomAdapterOnlyUsesBoundQueriesOnAnOpenMatchingDatabase() {
        val file = File("ai_memory")
        open class Unbound {
            fun isOpen() = true
            fun getPath() = file.path
            fun query(sql: String): Cursor = error(sql)
        }
        var bindings = emptyList<String>()
        class Bound : Unbound() {
            fun rawQuery(sql: String, args: Array<String>): Cursor {
                bindings = args.toList()
                return names()
            }
        }
        assertNull(ColorOsAiMemoryHook.adapter(Unbound(), file))
        assertNull(ColorOsAiMemoryHook.adapter(Bound(), File("other.db")))
        ColorOsAiMemoryHook.adapter(Bound(), file)!!.rawQuery("SELECT ?", arrayOf("abc")).close()
        assertEquals(listOf("abc"), bindings)
    }

    @Test fun queryErrorsDoNotEchoPrivateDetails() = runBlocking {
        val db = ReadOnlyQueryDatabase { _, _ -> error("secret") }
        assertFalse(Engine.execute(db, Engine.OP_RECENT_MEMORIES, JSONObject()).contains("secret"))
        val client = ColorOsMemoryBridgeClient { false to "secret" }
        assertFalse(client.query(Engine.OP_RECENT_MEMORIES, JSONObject()).exceptionOrNull()!!.message!!.contains("secret"))
    }

    @Test fun androidContentRuntimeEnvForwardsOnlyWhitelistedNonBlankVariables() {
        val fakeEnv = mapOf(
            "ANDROID_ROOT" to "/system",
            "ANDROID_DATA" to "/data",
            "BOOTCLASSPATH" to "/system/framework/framework.jar",
            "DEX2OATBOOTCLASSPATH" to "   ",
            "API_KEY" to "super-secret",
            "PATH" to "/custom/bin",
        )
        val filtered = ColorOsMemoryBridgeClient.androidContentRuntimeEnv { fakeEnv[it] }
        assertEquals(
            mapOf(
                "ANDROID_ROOT" to "/system",
                "ANDROID_DATA" to "/data",
                "BOOTCLASSPATH" to "/system/framework/framework.jar",
            ),
            filtered,
        )
        assertFalse("API_KEY" in filtered)
        assertFalse("PATH" in filtered)
        assertFalse("DEX2OATBOOTCLASSPATH" in filtered)
    }

    @Test fun isExpectedDatabaseFileAllowsAndroidDataDirSymlinkAndRejectsEscapingFileSymlink() {
        val root = Files.createTempDirectory("coloros-db-path-test").toFile()
        try {
            val realUserDir = File(root, "user/0/com.oplus.aimemory").apply { mkdirs() }
            val realDbDir = File(realUserDir, "databases").apply { mkdirs() }
            val realDb = File(realDbDir, "ai_memory").apply { writeText("cipher") }
            val symlinkDataRoot = File(root, "data")
            Files.createSymbolicLink(symlinkDataRoot.toPath(), File(root, "user/0").toPath())

            val symlinkedDbDir = File(symlinkDataRoot, "com.oplus.aimemory/databases")
            val symlinkedDbFile = File(symlinkedDbDir, "ai_memory")
            assertTrue(ColorOsAiMemoryHook.isExpectedDatabaseFile(symlinkedDbFile, symlinkedDbDir))
            assertTrue(ColorOsAiMemoryHook.isExpectedDatabaseFile(realDb, realDbDir))

            // A symlinked database file escaping outside databases/ must still be rejected.
            val outsideSecret = File(root, "outside.db").apply { writeText("nope") }
            val escapingLink = File(realDbDir, "memory.db")
            Files.createSymbolicLink(escapingLink.toPath(), outsideSecret.toPath())
            assertFalse(ColorOsAiMemoryHook.isExpectedDatabaseFile(escapingLink, realDbDir))

            // A symlinked file pointing to a different filename inside databases/ must also be rejected.
            val renamedLink = File(realDbDir, "memories.db")
            Files.createSymbolicLink(renamedLink.toPath(), realDb.toPath())
            assertFalse(ColorOsAiMemoryHook.isExpectedDatabaseFile(renamedLink, realDbDir))
        } finally {
            root.deleteRecursively()
        }
    }

    @Suppress("unused")
    private class FakeRoomDatabase {
        class CompanionObj {
            fun getOrCreate(ctx: android.content.Context): FakeRoomDatabase {
                val created = FakeRoomDatabase()
                instance = created
                return created
            }
        }

        companion object {
            @JvmField val companionObj = CompanionObj()
            @JvmField @Volatile var instance: FakeRoomDatabase? = null
        }
    }

    @Test fun resolveRoomInstanceReadsStaticSingletonOrInitializesViaCompanion() {
        FakeRoomDatabase.instance = null
        // Without a context, an uninitialized singleton returns null.
        assertNull(ColorOsAiMemoryHook.resolveRoomInstance(null, FakeRoomDatabase::class.java))

        // With an already-initialized singleton, returns it directly without needing a context.
        val existing = FakeRoomDatabase()
        FakeRoomDatabase.instance = existing
        assertSame(existing, ColorOsAiMemoryHook.resolveRoomInstance(null, FakeRoomDatabase::class.java))

        // Cold-start path: null singleton + Context initializes via Companion factory method.
        FakeRoomDatabase.instance = null
        val stubCtx = android.content.ContextWrapper(null)
        val created = ColorOsAiMemoryHook.resolveRoomInstance(stubCtx, FakeRoomDatabase::class.java)
        assertNotNull(created)
        assertSame(FakeRoomDatabase.instance, created)
        FakeRoomDatabase.instance = null
    }
}
