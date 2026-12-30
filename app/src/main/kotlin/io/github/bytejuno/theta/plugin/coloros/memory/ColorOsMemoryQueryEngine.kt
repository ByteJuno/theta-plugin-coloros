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
    const val OP_BRIEF_SUMMARIES = "brief_summaries"
    const val OP_SEARCH_PLACES = "search_places"

    private const val MAX_LIMIT = 30
    private const val DEFAULT_LIMIT = 10
    private const val MAX_FIELD_CHARS = 2400
    private const val MAX_RESULT_BYTES = 180 * 1024

    private val memoryText = listOf(
        "title", "content", "summary", "data_text", "data_text_cleanup", "data_abstract", "notes",
        "app_name", "package_name", "scene_name", "classify", "data_category", "ocr_entity",
    )
    private val memoryFields = listOf("memory_id", "id", "memory_type", "created_time", "create_time",
        "update_time", "start_time", "source_pkg", "pkg_name") + memoryText
    private val placeText = listOf("name", "title", "address", "city", "poi_name", "content", "detail",
        "full_address", "country", "province", "district", "location", "category", "sub_type", "reason", "insight")
    private val placeFields = listOf("memory_id", "associate_memory_id", "id", "create_time", "latitude", "longitude") + placeText
    private val relatedText = mapOf(
        "ocr_text" to listOf("content", "text", "ocr_text"),
        "ocr_entity" to listOf("content", "text"),
        "notes" to listOf("content", "text", "notes"),
        "attachments" to listOf("ocr_text", "text", "caption"),
        "memory_address" to placeText,
    )

    private fun active(columns: Set<String>, alias: String): List<String> =
        listOf("deleted", "recycle_time").filter { it in columns }.map { "$alias.${quoteIdentifier(it)} = 0" }

    private fun link(columns: Set<String>) = listOf("associate_memory_id", "memory_id").firstOrNull { it in columns }
    private fun key(columns: Set<String>) = listOf("memory_id", "id").firstOrNull { it in columns }

    internal fun validRequest(op: String, args: JSONObject): Boolean {
        val keys = when (op) {
            OP_SEARCH_MEMORIES, OP_RECENT_MEMORIES -> setOf("limit", "query", "memory_type")
            OP_SEARCH_PLACES -> setOf("limit", "query")
            OP_BRIEF_SUMMARIES -> emptySet()
            OP_GET_MEMORY -> setOf("memory_id")
            else -> return false
        }
        if (op == OP_GET_MEMORY && !args.has("memory_id")) return false
        return args.keys().asSequence().all { name ->
            val value = args.opt(name)
            name in keys && when (name) {
                "limit" -> value is Int && value in 1..MAX_LIMIT
                else -> value is String && '\u0000' !in value && when (name) {
                    "memory_id" -> value.isNotBlank() && value.length <= 128
                    "query" -> value.length <= 200
                    else -> value.length <= 64
                }
            }
        }
    }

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
            if (!validRequest(operation, args)) return errorJson("INVALID_ARGUMENT", "Invalid memory request.")
            val result = when (operation) {
                OP_SEARCH_MEMORIES -> searchMemories(database, args)
                OP_RECENT_MEMORIES -> searchMemories(database, args)
                OP_BRIEF_SUMMARIES -> briefSummaries(database)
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
            errorJson("QUERY_ERROR", "Memory query failed.")
        }
    }

    /** Fixed projection for opt-in briefings. Never fall back to a full memory row or OCR. */
    private fun briefSummaries(db: ReadOnlyQueryDatabase): String {
        val columns = tableColumns(db, "memories")
        val fields = listOf("title", "summary", "data_abstract").filter { it in columns }
        val order = listOf("created_time", "update_time", "create_time", "start_time", "id")
            .firstOrNull { it in columns }
        if (fields.isEmpty() || order == null) {
            return errorJson("SCHEMA_EMPTY", "Recent memory summaries are unavailable.")
        }
        val projection = fields.joinToString(", ") { "substr(" + quoteIdentifier(it) + ", 1, 160)" }
        val filters = active(columns, "memories")
        val where = if (filters.isEmpty()) "" else filters.joinToString(" AND ", " WHERE ")
        val sql = "SELECT $projection FROM memories$where ORDER BY " + quoteIdentifier(order) + " DESC LIMIT 5"
        val lines = linkedSetOf<String>()
        db.rawQuery(sql, null).use { cursor ->
            var remaining = 5
            while (remaining-- > 0 && cursor.moveToNext()) {
                fun value(name: String): String {
                    val i = fields.indexOf(name)
                    if (i < 0 || cursor.getType(i) != Cursor.FIELD_TYPE_STRING) return ""
                    return cursor.getString(i).orEmpty().take(320).replace(WHITESPACE, " ").trim()
                }
                val title = value("title")
                val summary = value("summary").ifBlank { value("data_abstract") }
                val line = listOf(title, summary).filter(String::isNotEmpty).distinct()
                    .joinToString("：").take(160).trimEnd { it.isHighSurrogate() || it.isWhitespace() }
                if (line.isNotEmpty()) lines.add(line)
            }
        }
        return JSONObject().put("ok", true).put("count", lines.size).put("summaries", JSONArray(lines)).toString()
    }

    private val WHITESPACE = Regex("[\\s\\p{Z}\\p{Cc}]+")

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
        val selectedCols = memoryFields.filter { it in columns }
        if (selectedCols.isEmpty()) {
            return errorJson("SCHEMA_EMPTY", "Unable to inspect readable columns on table 'memories'.")
        }

        val whereClauses = active(columns, "memories").toMutableList()
        val bindArgs = mutableListOf<String>()

        if (memoryType.isNotEmpty()) {
            if ("memory_type" !in columns) return errorJson("UNSUPPORTED_FILTER", "Memory type is unavailable.")
            whereClauses += "${quoteIdentifier("memory_type")} = ?"
            bindArgs += memoryType
        }
        if (query.isNotEmpty()) {
            val pattern = "%${escapeLike(query)}%"
            val searchable = memoryText.filter { it in columns }
            val subClauses = mutableListOf<String>()
            for (col in searchable) {
                subClauses += "${quoteIdentifier(col)} LIKE ? ESCAPE '\\'"
                bindArgs += pattern
            }
            val idCol = key(columns)
            if (idCol != null) {
                for ((table, fields) in relatedText) {
                    if (table !in tables) continue
                    val aux = tableColumns(db, table)
                    val join = link(aux) ?: continue
                    val terms = fields.filter { it in aux }.map {
                        bindArgs += pattern
                        "a.${quoteIdentifier(it)} LIKE ? ESCAPE '\\'"
                    }
                    if (terms.isEmpty()) continue
                    val conditions = active(aux, "a") + "a.${quoteIdentifier(join)} = memories.${quoteIdentifier(idCol)}" +
                        terms.joinToString(" OR ", "(", ")")
                    subClauses += "EXISTS (SELECT 1 FROM ${quoteIdentifier(table)} a WHERE ${conditions.joinToString(" AND ")})"
                }
            }
            if (subClauses.isEmpty()) return errorJson("UNSUPPORTED_FILTER", "No searchable memory fields.")
            whereClauses += "(" + subClauses.joinToString(" OR ") + ")"
        }

        val orderCol = listOf("created_time", "update_time", "create_time", "start_time", "id").firstOrNull { it in columns }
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
        val cols = memoryFields.filter { it in columns }
        val where = active(columns, "memories") + "${quoteIdentifier(idCol)} = ?"
        val sql = "SELECT ${cols.joinToString(", ") { quoteIdentifier(it) }} FROM memories WHERE ${where.joinToString(" AND ")} LIMIT 1"
        val rows = queryRows(db, sql, arrayOf(memoryId))
        if (rows.length() == 0) {
            return errorJson("NOT_FOUND", "Memory not found.")
        }
        val record = rows.getJSONObject(0)
        val related = JSONObject()
        for ((auxTable, fields) in relatedText) {
            if (auxTable !in tables) continue
            val auxCols = tableColumns(db, auxTable)
            val joinCol = link(auxCols) ?: continue
            val selected = (if (auxTable == "memory_address") placeFields else fields).filter { it in auxCols }
            if (selected.isEmpty()) continue
            val condition = active(auxCols, "a") + "a.${quoteIdentifier(joinCol)} = ?"
            val auxSql = "SELECT ${selected.joinToString(", ") { quoteIdentifier(it) }} FROM ${quoteIdentifier(auxTable)} a WHERE ${condition.joinToString(" AND ")} LIMIT 5"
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
        val selected = placeFields.filter { it in columns }
        if (selected.isEmpty()) return errorJson("SCHEMA_EMPTY", "No readable place fields.")
        val bindArgs = mutableListOf<String>()
        val conditions = active(columns, "p").toMutableList()
        val parent = link(columns)
        if (parent != null || targetTable == "memory_address") {
            val memories = tableColumns(db, "memories")
            val id = key(memories)
            if (id == null || parent == null) return errorJson("SCHEMA_MISSING_ID", "Cannot verify parent memory.")
            val check = active(memories, "m") + "m.${quoteIdentifier(id)} = p.${quoteIdentifier(parent)}"
            conditions += "EXISTS (SELECT 1 FROM memories m WHERE ${check.joinToString(" AND ")})"
        }
        if (query.isNotEmpty()) {
            val pattern = "%${escapeLike(query)}%"
            val textCols = placeText.filter { it in columns }
            if (textCols.isEmpty()) return errorJson("UNSUPPORTED_FILTER", "No searchable place fields.")
            textCols.forEach { bindArgs += pattern }
            conditions += textCols.joinToString(" OR ", "(", ")") { "${quoteIdentifier(it)} LIKE ? ESCAPE '\\'" }
        }
        val where = if (conditions.isEmpty()) "" else conditions.joinToString(" AND ", " WHERE ")
        val sql = "SELECT ${selected.joinToString(", ") { quoteIdentifier(it) }} FROM ${quoteIdentifier(targetTable)} p$where LIMIT $limit"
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
                        Cursor.FIELD_TYPE_BLOB -> Unit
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
