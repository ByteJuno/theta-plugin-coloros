package io.github.bytejuno.theta.plugin.coloros.memory

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun interface ReadOnlyQueryDatabase {
    fun rawQuery(sql: String, args: Array<String>?): Cursor
}

/**
 * Cleanroom read-only query engine for ColorOS AI Memory (闪记 / 小布记忆) SQLite databases.
 * Introspects actual table columns dynamically so ColorOS 15/16/17 schema changes degrade gracefully.
 */
object ColorOsMemoryQueryEngine {
    const val OP_SEARCH_MEMORIES = "search_memories"
    const val OP_RECENT_MEMORIES = "recent_memories"
    const val OP_GET_MEMORY = "get_memory"
    const val OP_SEARCH_PLACES = "search_places"

    private const val MAX_LIMIT = 30
    private const val DEFAULT_LIMIT = 10
    private const val MAX_FIELD_CHARS = 2400
    private const val MAX_RESULT_BYTES = 180 * 1024

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun isPlaintextSqliteFile(file: File): Boolean {
        if (!file.isFile || file.length() < SQLITE_HEADER.size) return false
        return runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(SQLITE_HEADER.size)
                val read = input.read(head)
                read == SQLITE_HEADER.size && head.contentEquals(SQLITE_HEADER)
            }
        }.getOrDefault(false)
    }

    fun quoteIdentifier(identifier: String): String {
        require(Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(identifier)) { "Unsafe SQL identifier: $identifier" }
        return "\"$identifier\""
    }

    fun escapeLike(raw: String): String =
        raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    fun execute(database: SQLiteDatabase, operation: String, args: JSONObject): String =
        execute(ReadOnlyQueryDatabase { sql, sel -> database.rawQuery(sql, sel) }, operation, args)

    internal fun execute(database: ReadOnlyQueryDatabase, operation: String, args: JSONObject): String {
        return try {
            val result = when (operation) {
                OP_SEARCH_MEMORIES -> searchMemories(database, args)
                OP_RECENT_MEMORIES -> recentMemories(database, args)
                OP_GET_MEMORY -> getMemory(database, args)
                OP_SEARCH_PLACES -> searchPlaces(database, args)
                else -> errorJson("UNSUPPORTED_OP", "Unsupported operation: $operation")
            }
            if (result.toByteArray(Charsets.UTF_8).size > MAX_RESULT_BYTES) {
                errorJson("RESULT_TOO_LARGE", "Query response exceeded size bound; reduce limit or narrow query.")
            } else {
                result
            }
        } catch (error: Exception) {
            errorJson("QUERY_ERROR", error.message?.take(240) ?: error.javaClass.simpleName)
        }
    }

    private fun recentMemories(db: ReadOnlyQueryDatabase, args: JSONObject): String {
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        return runMemoriesQuery(db, query = "", memoryType = args.optString("memory_type", ""), limit = limit)
    }

    private fun searchMemories(db: ReadOnlyQueryDatabase, args: JSONObject): String {
        val query = args.optString("query", "").trim()
        val memoryType = args.optString("memory_type", "").trim()
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        return runMemoriesQuery(db, query = query, memoryType = memoryType, limit = limit)
    }

    private fun runMemoriesQuery(
        db: ReadOnlyQueryDatabase,
        query: String,
        memoryType: String,
        limit: Int,
    ): String {
        val tables = listTables(db)
        if ("memories" !in tables) {
            return errorJson("TABLE_MISSING", "ColorOS AI Memory table 'memories' was not found.")
        }
        val columns = tableColumns(db, "memories")
        val selectedCols = pickColumns(
            columns,
            listOf(
                "memory_id", "id", "title", "content", "summary", "memory_type",
                "source_pkg", "pkg_name", "start_time", "create_time", "update_time",
            ),
        )
        if (selectedCols.isEmpty()) {
            return errorJson("SCHEMA_EMPTY", "Unable to inspect readable columns on table 'memories'.")
        }

        val whereClauses = mutableListOf<String>()
        val bindArgs = mutableListOf<String>()

        if (memoryType.isNotEmpty() && "memory_type" in columns) {
            whereClauses += "${quoteIdentifier("memory_type")} = ?"
            bindArgs += memoryType
        }
        if (query.isNotEmpty()) {
            val pattern = "%${escapeLike(query)}%"
            val searchable = listOf("title", "content", "summary").filter { it in columns }
            val subClauses = mutableListOf<String>()
            for (col in searchable) {
                subClauses += "${quoteIdentifier(col)} LIKE ? ESCAPE '\\'"
                bindArgs += pattern
            }
            val idCol = if ("memory_id" in columns) "memory_id" else if ("id" in columns) "id" else null
            if (idCol != null) {
                for ((auxTable, auxTextCol) in listOf("ocr_text" to "content", "notes" to "content", "ocr_entity" to "content")) {
                    if (auxTable in tables) {
                        val auxCols = tableColumns(db, auxTable)
                        val joinCol = when {
                            "associate_memory_id" in auxCols -> "associate_memory_id"
                            "memory_id" in auxCols -> "memory_id"
                            else -> null
                        }
                        if (joinCol != null && auxTextCol in auxCols) {
                            subClauses += "EXISTS (SELECT 1 FROM ${quoteIdentifier(auxTable)} WHERE ${quoteIdentifier(auxTable)}.${quoteIdentifier(joinCol)} = memories.${quoteIdentifier(idCol)} AND ${quoteIdentifier(auxTable)}.${quoteIdentifier(auxTextCol)} LIKE ? ESCAPE '\\')"
                            bindArgs += pattern
                        }
                    }
                }
            }
            if (subClauses.isNotEmpty()) {
                whereClauses += "(" + subClauses.joinToString(" OR ") + ")"
            }
        }

        val orderCol = listOf("update_time", "create_time", "start_time", "id").firstOrNull { it in columns }
        val sql = buildString {
            append("SELECT ")
            append(selectedCols.joinToString(", ") { quoteIdentifier(it) })
            append(" FROM memories")
            if (whereClauses.isNotEmpty()) {
                append(" WHERE ").append(whereClauses.joinToString(" AND "))
            }
            if (orderCol != null) {
                append(" ORDER BY ").append(quoteIdentifier(orderCol)).append(" DESC")
            }
            append(" LIMIT ").append(limit)
        }
        val rows = queryRows(db, sql, bindArgs.toTypedArray())
        return JSONObject()
            .put("ok", true)
            .put("count", rows.length())
            .put("memories", rows)
            .toString()
    }

    private fun getMemory(db: ReadOnlyQueryDatabase, args: JSONObject): String {
        val memoryId = args.optString("memory_id", "").trim()
        if (memoryId.isEmpty()) return errorJson("INVALID_ARGUMENT", "memory_id is required.")
        val tables = listTables(db)
        if ("memories" !in tables) return errorJson("TABLE_MISSING", "Table 'memories' not found.")
        val columns = tableColumns(db, "memories")
        val idCol = when {
            "memory_id" in columns -> "memory_id"
            "id" in columns -> "id"
            else -> return errorJson("SCHEMA_MISSING_ID", "No memory_id column found.")
        }
        val cols = columns.sorted().take(24)
        val sql = "SELECT ${cols.joinToString(", ") { quoteIdentifier(it) }} FROM memories WHERE ${quoteIdentifier(idCol)} = ? LIMIT 1"
        val rows = queryRows(db, sql, arrayOf(memoryId))
        if (rows.length() == 0) {
            return errorJson("NOT_FOUND", "Memory '$memoryId' not found.")
        }
        val record = rows.getJSONObject(0)
        val related = JSONObject()
        for (auxTable in listOf("ocr_text", "notes", "memory_address", "ocr_entity")) {
            if (auxTable !in tables) continue
            val auxCols = tableColumns(db, auxTable)
            val joinCol = when {
                "associate_memory_id" in auxCols -> "associate_memory_id"
                "memory_id" in auxCols -> "memory_id"
                else -> continue
            }
            val selected = auxCols.sorted().take(12)
            val auxSql = "SELECT ${selected.joinToString(", ") { quoteIdentifier(it) }} FROM ${quoteIdentifier(auxTable)} WHERE ${quoteIdentifier(joinCol)} = ? LIMIT 5"
            val auxRows = queryRows(db, auxSql, arrayOf(memoryId))
            if (auxRows.length() > 0) related.put(auxTable, auxRows)
        }
        return JSONObject()
            .put("ok", true)
            .put("memory", record)
            .put("related", related)
            .toString()
    }

    private fun searchPlaces(db: ReadOnlyQueryDatabase, args: JSONObject): String {
        val query = args.optString("query", "").trim()
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val tables = listTables(db)
        val targetTable = when {
            "places" in tables -> "places"
            "memory_address" in tables -> "memory_address"
            else -> return errorJson("TABLE_MISSING", "No saved places table found in ColorOS AI Memory.")
        }
        val columns = tableColumns(db, targetTable)
        val selected = columns.sorted().take(16)
        val bindArgs = mutableListOf<String>()
        val where = if (query.isNotEmpty()) {
            val pattern = "%${escapeLike(query)}%"
            val textCols = columns.filter {
                it in setOf("name", "title", "address", "city", "poi_name", "content", "detail")
            }
            if (textCols.isEmpty()) "" else {
                textCols.forEach { bindArgs += pattern }
                " WHERE " + textCols.joinToString(" OR ") { "${quoteIdentifier(it)} LIKE ? ESCAPE '\\'" }
            }
        } else ""
        val sql = "SELECT ${selected.joinToString(", ") { quoteIdentifier(it) }} FROM ${quoteIdentifier(targetTable)}$where LIMIT $limit"
        val rows = queryRows(db, sql, bindArgs.toTypedArray())
        return JSONObject()
            .put("ok", true)
            .put("table", targetTable)
            .put("count", rows.length())
            .put("places", rows)
            .toString()
    }

    private fun listTables(db: ReadOnlyQueryDatabase): Set<String> {
        val result = linkedSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                if (!name.isNullOrBlank()) result += name
            }
        }
        return result
    }

    private fun tableColumns(db: ReadOnlyQueryDatabase, table: String): Set<String> {
        val result = linkedSetOf<String>()
        db.rawQuery("PRAGMA table_info(${quoteIdentifier(table)})", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                val col = if (nameIdx >= 0) cursor.getString(nameIdx) else cursor.getString(1)
                if (!col.isNullOrBlank()) result += col
            }
        }
        return result
    }

    private fun pickColumns(available: Set<String>, preferred: List<String>): List<String> {
        val matched = preferred.filter { it in available }
        return if (matched.isNotEmpty()) matched else available.sorted().take(10)
    }

    private fun queryRows(db: ReadOnlyQueryDatabase, sql: String, args: Array<String>): JSONArray {
        val array = JSONArray()
        db.rawQuery(sql, if (args.isEmpty()) null else args).use { cursor ->
            val colCount = cursor.columnCount
            while (cursor.moveToNext()) {
                val obj = JSONObject()
                for (i in 0 until colCount) {
                    val colName = cursor.getColumnName(i) ?: continue
                    when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> Unit
                        Cursor.FIELD_TYPE_INTEGER -> obj.put(colName, cursor.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> obj.put(colName, cursor.getDouble(i))
                        Cursor.FIELD_TYPE_STRING -> {
                            val text = cursor.getString(i).orEmpty()
                            obj.put(colName, if (text.length > MAX_FIELD_CHARS) text.take(MAX_FIELD_CHARS) + "…" else text)
                        }
                        Cursor.FIELD_TYPE_BLOB -> obj.put(colName, "<blob:${cursor.getBlob(i)?.size ?: 0}B>")
                    }
                }
                array.put(obj)
            }
        }
        return array
    }

    private fun errorJson(code: String, message: String): String =
        JSONObject().put("ok", false).put("code", code).put("error", message).toString()
}
