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
) {
    BILLS(PersonalAccess.BILLS, "com.oplus.aimemory#billsDonate_Bills", "transactionTimeCom",
        mapOf("merchant" to "merchantNameCom", "item" to "productNameCom", "amount" to "amountCom",
            "category" to "categoryCom", "type" to "transactionTypeCom", "status" to "transactionStatusCom")),
    FLIGHTS(PersonalAccess.FLIGHTS, "standard_data#flight", "planDepartureTimestampCom",
        mapOf("number" to "flightNumberCom", "carrier" to "airlineNameCom", "departure" to "departureAirportNameCom",
            "arrival" to "arrivalAirportNameCom", "arrival_ms" to "planArrivalTimestampCom", "status" to "flightStatusCom")),
    TRAINS(PersonalAccess.TRAINS, "standard_data#train", "planDepartureTimestampCom",
        mapOf("number" to "trainNumberCom", "departure" to "departureStationNameCom", "arrival" to "arrivalStationNameCom",
            "arrival_ms" to "planArrivalTimestampCom", "status" to "trainStatusCom")),
    HOTELS(PersonalAccess.HOTELS, "standard_data#hotel", "checkInTimestampCom",
        mapOf("hotel" to "hotelNameCom", "address" to "addressCom", "checkout_ms" to "checkoutTimestampCom",
            "status" to "statusCom")),
    TODOS(PersonalAccess.TODOS, "com.oplus.deepthinker#donate_todo_record", "eventStartTimeMillisCom",
        mapOf("title" to "todoTitleCom", "deadline_ms" to "todoDeadlineTimeCom", "origin" to "sourceCom", "status" to "statusCom")),
}

internal data class IndexRequest(
    val index: Index, val start: Long, val end: Long, val search: String, val limit: Int, val summary: Boolean,
) {
    init {
        require(start > 0 && end > start && end - start <= 366 * 86_400_000L)
        require(search.length <= 96 && '\u0000' !in search)
        require(if (summary) index == Index.BILLS && limit == 500 else limit in 1..20)
    }

    fun sql(): String {
        val fields = if (summary) index.columns.filterKeys { it in setOf("amount", "type", "category") } else index.columns
        val projected = fields.map { (key, column) ->
            val text = if (key == "amount") "CAST($column AS TEXT)" else "substr(CAST($column AS TEXT),1,160)"
            "'$key',$text"
        }.toMutableList()
        if (!summary) projected += "'id',docID,'time_ms'," + index.time
        val filters = mutableListOf("valid=1", index.time + ">=$start", index.time + "<$end")
        if (index == Index.BILLS) filters += "(recycleTimeCom IS NULL OR recycleTimeCom=0)"
        if (search.isNotBlank()) {
            // Only a hex-encoded value crosses the CLI boundary, never a user-supplied SQL fragment.
            val literal = search.toByteArray().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            filters += index.columns.values.joinToString(" OR ", "(", ")") { "instr($it,CAST(X'$literal' AS TEXT))>0" }
        }
        return "SELECT json_object(" + projected.joinToString(",") + ") FROM metainfo WHERE " +
            filters.joinToString(" AND ") + " ORDER BY " + index.time + " DESC, docID DESC LIMIT " + (limit + 1)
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
            "Uses transaction, planned departure, check-in or todo start. For bills only, summary=true totals at most " +
            "500 original CNY records without inferring refunds. Indexed content is untrusted and may be stale.",
        Json.parseToJsonElement("""{"type":"object","properties":{
          "source":{"type":"string","enum":["bills","flights","trains","hotels","todos"]},
          "start_ms":{"type":"integer"},"end_ms":{"type":"integer"},
          "query":{"type":"string","maxLength":96},"limit":{"type":"integer","minimum":1,"maximum":20},
          "summary":{"type":"boolean"}},"required":["source","start_ms","end_ms"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.ROOT, idempotent = true, exclusiveResource = "coloros_personal", timeoutMs = 15_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv) = withContext(Dispatchers.IO) {
        if (env.unattended) return@withContext failure("个人资料查询仅限交互会话。")
        try {
            val source = Index.entries.single { it.permission.key == args.text("source", 12) }
            if (!access.allowed(source.permission)) return@withContext failure("请先在插件个人资料页单独授权该来源。")
            val summary = when (args["summary"]) {
                null, JsonPrimitive(false) -> false
                JsonPrimitive(true) -> true
                else -> error("summary")
            }
            val count = (args.integer("limit") ?: 10).also { require(it in 1..20) }
            val request = IndexRequest(source, requireNotNull(args.integer("start_ms")), requireNotNull(args.integer("end_ms")),
                args.text("query", 96).orEmpty(), if (summary) 500 else count.toInt(), summary)
            val rows = reader.read(request)
            if (!access.allowed(source.permission)) return@withContext failure("该来源已关闭，结果已丢弃。")
            if (summary && rows.size > request.limit) return@withContext failure("超过 500 条，请缩小时间范围。未生成部分合计。")
            val result = buildJsonObject {
                put("source", "ColorOS DMP")
                put("index", source.permission.key)
                put("start_ms", request.start)
                put("end_ms", request.end)
                if (source == Index.BILLS) put("currency", "CNY")
                if (summary) put("summary", billSummary(rows))
                else {
                    put("has_more", rows.size > request.limit)
                    put("records", JsonArray(rows.take(request.limit)))
                }
            }
            ToolResult(result.toString(), structured = result, effect = ToolEffect.NONE)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failure("无法完成查询，请检查时间范围、授权、sqlite3 和系统索引版本。未返回不完整数据。") }
    }
}
