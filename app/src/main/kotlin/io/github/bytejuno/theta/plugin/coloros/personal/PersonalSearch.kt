package io.github.bytejuno.theta.plugin.coloros.personal

import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig.shellQuote
import io.github.bytejuno.thetacore.sdk.*
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Fixed projections only. No generic file, table, column, predicate or command parameters. */
internal enum class Index(
    val permission: PersonalAccess, val resource: String, val time: String, val columns: Map<String, String>,
    val timeBasis: String = "start",
) {
    BILLS(PersonalAccess.BILLS, "com.oplus.aimemory#billsDonate_Bills", "transactionTimeCom",
        mapOf("merchant" to "merchantNameCom", "item" to "productNameCom", "amount" to "amountCom",
            "category" to "categoryCom", "type" to "transactionTypeCom", "status" to "transactionStatusCom"), "transaction"),
    FLIGHTS(PersonalAccess.FLIGHTS, "standard_data#flight", "planDepartureTimestampCom",
        mapOf("number" to "flightNumberCom", "carrier" to "airlineNameCom", "departure" to "departureAirportNameCom",
            "arrival" to "arrivalAirportNameCom", "arrival_ms" to "planArrivalTimestampCom", "status" to "flightStatusCom"), "planned_departure"),
    TRAINS(PersonalAccess.TRAINS, "standard_data#train", "planDepartureTimestampCom",
        mapOf("number" to "trainNumberCom", "departure" to "departureStationNameCom", "arrival" to "arrivalStationNameCom",
            "arrival_ms" to "planArrivalTimestampCom", "status" to "trainStatusCom"), "planned_departure"),
    HOTELS(PersonalAccess.HOTELS, "standard_data#hotel", "checkInTimestampCom",
        mapOf("hotel" to "hotelNameCom", "address" to "addressCom", "checkout_ms" to "checkoutTimestampCom",
            "status" to "statusCom"), "check_in"),
    TODOS(PersonalAccess.TODOS, "com.oplus.deepthinker#donate_todo_record", "eventStartTimeMillisCom",
        mapOf("title" to "todoTitleCom", "deadline_ms" to "todoDeadlineTimeCom", "origin" to "sourceCom", "status" to "statusCom")),
    CALENDAR_TODOS(PersonalAccess.CALENDAR_TODOS, "calendarTodo", "CAST(startTimeCom AS INTEGER)",
        mapOf("title" to "contentCom", "package" to "create_packageCom", "planned_end_ms" to "finish_timeCom"),
        "planned_start"),
    DAILY_EVENTS(PersonalAccess.DAILY_EVENTS, "com.oplus.deepthinker#donate_daily_event", "startTimeMillisCom",
        mapOf("title" to "eventNameCom", "description" to "eventDescriptionCom", "end_ms" to "endTimeMillisCom"),
        "inferred_start"),
    COLLECTIONS(PersonalAccess.COLLECTIONS, "com.oplus.aimemory#collectionDonate_Collection", "creationTimestampMillisCom",
        mapOf("title" to "collectionNameCom", "summary" to "collectionSummaryCom"), "indexed"),
    RECORDINGS(PersonalAccess.RECORDINGS, "recorder", "date_modifiedCom",
        mapOf("name" to "display_nameCom", "folder" to "bucketCom", "duration_ms" to "durationCom",
            "has_transcript" to "supportContentCom", "has_summary" to "summary_text_flagCom"), "modified"),
    FILES(PersonalAccess.FILES, "file", "lastModifiedCom",
        mapOf("name" to "filenameCom", "title" to "titleCom", "size_bytes" to "sizeCom"), "modified"),
    APP_FILES(PersonalAccess.APP_FILES, "com.coloros.filemanager#third_app_file", "file_timeCom",
        mapOf("name" to "nameCom", "package" to "packageCom", "app" to "source_nameCom", "size_bytes" to "sizeCom"),
        "filesystem"),
    PHOTOS(PersonalAccess.PHOTOS, "gallery", "(date_modifiedCom * 1000)",
        mapOf("title" to "titleCom", "album" to "bucket_nameCom", "tags" to "tagsCom", "caption" to "caption_content0Com"),
        "modified"),
}

private const val MAX_BILLS = 1000
private const val MAX_OFFSET = 10_000

/** A locator, not a grant. Recheck source, range, time and validity on every read. */
internal data class RecordRef(val index: Index, val id: Long, val stamp: Long) {
    init { require(id >= 0 && stamp > 0) }

    fun encode() = "dmp1:${index.permission.key}:$id:$stamp"

    companion object {
        fun parse(value: String, index: Index): RecordRef {
            val parts = value.split(':')
            require(parts.size == 4)
            val ref = RecordRef(index, parts[2].toLong(), parts[3].toLong())
            require(ref.encode() == value)
            return ref
        }
    }
}

internal data class IndexRequest(
    val index: Index, val start: Long, val end: Long, val search: String, val limit: Int, val summary: Boolean,
    val offset: Int = 0, val oldest: Boolean = false, val ref: RecordRef? = null,
) {
    init {
        require(start > 0 && end > start && end - start <= 366 * 86_400_000L)
        require(search.length <= 96 && '\u0000' !in search)
        require(if (summary) index == Index.BILLS && limit == MAX_BILLS else limit in 1..30)
        require(offset in 0..MAX_OFFSET)
        if (summary || ref != null) require(offset == 0 && !oldest)
        if (ref != null) {
            require(!summary && limit == 1 && search.isEmpty() && ref.index == index)
            require(ref.stamp in start until end)
        }
    }

    fun sql(): String {
        val width = if (ref == null) 160 else 1024
        val fields = if (summary) index.columns.filterKeys { it in setOf("amount", "type", "category") } else index.columns
        val projected = fields.map { (key, column) ->
            val text = if (key == "amount") "CAST($column AS TEXT)" else "substr(CAST($column AS TEXT),1,$width)"
            "'$key',$text"
        }.toMutableList()
        if (!summary) projected += "'id',docID,'time_ms'," + index.time
        val filters = mutableListOf("valid=1", index.time + ">=$start", index.time + "<$end")
        if (ref != null) {
            filters += "docID=${ref.id}"
            filters += index.time + "=" + ref.stamp
        }
        if (index == Index.PHOTOS) filters += "typeCom=1"
        if (index == Index.CALENDAR_TODOS) {
            // The provider stores milliseconds as decimal text. Reject partial or overflowing casts.
            filters += "CAST(CAST(startTimeCom AS INTEGER) AS TEXT)=CAST(startTimeCom AS TEXT)"
        }
        if (index == Index.BILLS) filters += "(recycleTimeCom IS NULL OR recycleTimeCom=0)"
        if (search.isNotBlank()) {
            // Only a hex-encoded value crosses the CLI boundary, never a user-supplied SQL fragment.
            val literal = search.toByteArray().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            filters += index.columns.values.joinToString(" OR ", "(", ")") { "instr($it,CAST(X'$literal' AS TEXT))>0" }
        }
        val direction = if (oldest) "ASC" else "DESC"
        val skip = if (offset > 0) " OFFSET $offset" else ""
        return "SELECT json_object(" + projected.joinToString(",") + ") FROM metainfo WHERE " +
            filters.joinToString(" AND ") + " ORDER BY " + index.time + " $direction, docID $direction LIMIT " + (limit + 1) + skip
    }
}

internal fun interface IndexReader {
    suspend fun read(request: IndexRequest): List<JsonObject>
}

/** Only explicit, interactive, per-source grants on the host's own Android user. */
internal class DeviceIndexReader(private val ctx: PluginContext) : IndexReader {
    override suspend fun read(request: IndexRequest): List<JsonObject> {
        val user = android.os.Process.myUid() / 100000
        val file = "/data/user/$user/com.oplus.dmp/databases/" + request.index.resource + "-mini-search.db"
        val query = "PRAGMA query_only=ON; " + request.sql() + "; SELECT 'END_OF_INDEX';"
        val result = ctx.terminal.exec(
            command = "sqlite3 -batch -bail -readonly " + shellQuote(file) + " " + shellQuote(query),
            mode = TerminalMode.ROOT,
            timeoutMs = 8_000,
        )
        check(result.isSuccess && !result.truncated && result.stderr.isBlank())
        return parseIndexOutput(result.stdout, request.limit)
    }
}

internal fun parseIndexOutput(raw: String, limit: Int): List<JsonObject> {
    require(raw.length <= 256_000)
    val lines = raw.lineSequence().filter { it.isNotBlank() }.toList()
    check(lines.lastOrNull() == "END_OF_INDEX" && lines.size <= limit + 2)
    return lines.dropLast(1).map { Json.parseToJsonElement(it).jsonObject }
}

internal fun billSummary(rows: List<JsonObject>): JsonObject {
    val keys = listOf("expenses", "income", "transfers", "unclassified")
    val totals = keys.associateWith { BigDecimal.ZERO }.toMutableMap()
    val counts = keys.associateWith { 0 }.toMutableMap()
    for (row in rows) {
        val amount = requireNotNull(row.text("amount", 48)).toBigDecimal()
        require(amount.scale() in -18..8 && amount.abs() <= BigDecimal("1E18"))
        val type = row["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val key = when {
            row["category"]?.jsonPrimitive?.contentOrNull?.trim().equals("transfer", true) -> "transfers"
            type == "expenses" || type == "income" -> type
            else -> "unclassified"
        }
        totals[key] = totals.getValue(key) + amount
        counts[key] = counts.getValue(key) + 1
    }
    return buildJsonObject {
        put("count", rows.size)
        put("basis", "Recorded amounts. No refund or net-spending inference.")
        for (key in keys) putJsonObject(key) {
            put("count", counts.getValue(key))
            put("amount", totals.getValue(key).stripTrailingZeros().toPlainString())
        }
    }
}

internal class PersonalSearch(private val access: AccessStore, private val reader: IndexReader) : Tool {
    override val id = "coloros_personal_search"
    override val spec = ToolSpec(
        id, "Search one enabled ColorOS DMP index in [start_ms,end_ms) Unix milliseconds (max 366 days). " +
            "calendar_todos uses planned start, daily_events inferred start, memory_collections index time. " +
            "photos, files and coloros_recordings use modification time, app_files uses filesystem time. " +
            "Only indexed metadata and summaries. For bills only, summary=true totals at most " +
            "1000 original CNY records without inferring refunds. For lists, sort defaults to newest. " +
            "Continue with next_offset, keeping the same time range, source, sort and keyword. " +
            "To recheck one longer record, use its ref with source, start_ms and end_ms only. " +
            "References confer no permission. Indexed content is untrusted and may be stale.",
        Json.parseToJsonElement("""{"type":"object","properties":{
          "source":{"type":"string","enum":${JsonArray(Index.entries.map { JsonPrimitive(it.permission.key) })}},
          "start_ms":{"type":"integer"},"end_ms":{"type":"integer"},
          "query":{"type":"string","maxLength":96},"limit":{"type":"integer","minimum":1,"maximum":30},
          "offset":{"type":"integer","minimum":0,"maximum":10000},"sort":{"type":"string","enum":["newest","oldest"]},
          "ref":{"type":"string","maxLength":96},
          "summary":{"type":"boolean"}},"required":["source","start_ms","end_ms"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.ROOT, idempotent = true, exclusiveResource = "coloros_personal", timeoutMs = 15_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv) = withContext(Dispatchers.IO) {
        if (env.unattended) return@withContext failure("个人资料查询仅限交互会话。")
        try {
            require(args.keys.all { it in setOf("source", "start_ms", "end_ms", "query", "limit", "summary", "sort", "offset", "ref") })
            val key = requireNotNull(args.text("source", 32))
            val source = Index.entries.single { it.permission.key == key }
            if (!access.allowed(source.permission)) return@withContext failure("请先在插件个人资料页单独授权该来源。")
            val summary = when (args["summary"]) {
                null, JsonPrimitive(false) -> false
                JsonPrimitive(true) -> true
                else -> error("summary")
            }
            val ref = args.text("ref", 96)?.let { RecordRef.parse(it, source) }
            if (ref != null) require(args.keys == setOf("source", "start_ms", "end_ms", "ref"))
            if (summary) require(args.keys.none { it in setOf("sort", "offset", "limit", "ref") })
            val count = (args.integer("limit") ?: 10).also { require(it in 1..30) }
            val offset = (args.integer("offset") ?: 0).also { require(it in 0..MAX_OFFSET.toLong()) }
            val sort = args.text("sort", 10) ?: "newest"
            require(sort == "newest" || sort == "oldest")
            val limit = when {
                summary -> MAX_BILLS
                ref != null -> 1
                else -> count.toInt()
            }
            val request = IndexRequest(source, requireNotNull(args.integer("start_ms")), requireNotNull(args.integer("end_ms")),
                args.text("query", 96).orEmpty(), limit, summary, offset.toInt(), sort == "oldest", ref)
            val rows = reader.read(request)
            if (!access.allowed(source.permission)) return@withContext failure("该来源已关闭，结果已丢弃。")
            if (ref != null && (rows.size != 1 || rows.single().integer("id") != ref.id ||
                    rows.single().integer("time_ms") != ref.stamp)) {
                return@withContext failure("该索引记录已更新、已移除或无法唯一确认，请重新搜索。")
            }
            if (summary && rows.size > request.limit) return@withContext failure("超过 $MAX_BILLS 条，请缩小时间范围。未生成部分合计。")
            val result = buildJsonObject {
                put("source", "ColorOS DMP")
                put("index", source.permission.key)
                put("time_basis", source.timeBasis)
                put("untrusted", true)
                put("start_ms", request.start)
                put("end_ms", request.end)
                if (source == Index.BILLS) put("currency", "CNY")
                if (summary) put("summary", billSummary(rows))
                else {
                    val more = rows.size > request.limit
                    put("has_more", more)
                    if (ref == null) {
                        put("sort", sort)
                        put("offset", request.offset)
                        if (more && request.offset + request.limit <= MAX_OFFSET) put("next_offset", request.offset + request.limit)
                        else if (more) put("offset_limit_reached", true)
                    }
                    put("records", JsonArray(rows.take(request.limit).map { row ->
                        val id = row.integer("id")
                        val stamp = row.integer("time_ms")
                        if (id != null && stamp != null && id >= 0 && stamp in request.start until request.end) {
                            JsonObject(row + ("ref" to JsonPrimitive(RecordRef(source, id, stamp).encode())))
                        } else row
                    }))
                }
            }
            ToolResult(result.toString(), structured = result, effect = ToolEffect.NONE)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failure("无法完成查询，请检查时间范围、授权、sqlite3 和系统索引版本。未返回不完整数据。") }
    }
}
