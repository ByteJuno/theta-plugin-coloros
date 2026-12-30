package io.github.bytejuno.theta.plugin.coloros.personal

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PersonalToolsTest {
    private val prefs = object : PluginPrefs {
        val data = mutableMapOf<String, String>()
        override fun get(key: String) = data[key]
        override fun put(key: String, value: String?) { if (value == null) remove(key) else data[key] = value }
        override fun remove(key: String) { data.remove(key) }
    }
    private val access = AccessStore(prefs)
    private val id = "e3678d52-f0cd-4edb-bc97-27aa7deb71e7"
    private var record: Note? = Note(id, "Title", "Hello", 5)
    private var pageRows: List<Note>? = null
    private var reads = 0
    private var changes = 0
    private var ignoreWrites = false
    private val notes = object : NoteStore {
        override fun find(request: NoteRequest): List<Note> {
            reads++
            val byTime = compareBy<Note> { it.modified }
            val order = if (request.oldest) byTime else byTime.reversed()
            return (pageRows ?: listOfNotNull(record)).filter {
                (request.id == null || it.id == request.id) &&
                    (request.query in it.body || request.query in it.title) &&
                    (request.start == null || it.modified >= request.start) &&
                    (request.end == null || it.modified < request.end)
            }.sortedWith(order.thenBy { it.id }).drop(request.offset).take(request.limit)
        }
        override fun create(title: String, body: String): String {
            changes++
            if (!ignoreWrites) record = Note(id, title, body, 6)
            return id
        }
        override fun recycle(id: String): Boolean {
            changes++
            if (!ignoreWrites) record = null
            return true
        }
    }
    private val read = NoteTool(access, notes, false)
    private val write = NoteTool(access, notes, true)
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val create = json("""{"action":"create","content":"Hello world","title":"new"}""")
    private val recycle = json("""{"action":"recycle","note_id":"$id","updated_ms":5}""")
    private fun env(unattended: Boolean = false, decision: (String) -> Boolean = { false }) =
        ToolEnv("run", "session", "call", unattended, { _, _ -> }, onInput = { prompt, _ ->
            buildJsonObject { put("confirm", decision(prompt)) }
        })
    private fun enableNotes() {
        access.toggle(PersonalAccess.NOTES, true)
        access.toggle(PersonalAccess.NOTES_WRITE, true)
    }

    @Test fun defaultOffAndReadRevocationAlsoClearsWrite() = runBlocking {
        assertTrue(PersonalAccess.entries.none(access::allowed))
        assertTrue(read.call(json("{}"), env()).isError)
        assertTrue(write.call(create, env { true }).isError)
        assertThrows(IllegalStateException::class.java) { access.toggle(PersonalAccess.NOTES_WRITE, true) }
        enableNotes()
        access.toggle(PersonalAccess.NOTES, false)
        access.toggle(PersonalAccess.NOTES, true)
        assertFalse(access.allowed(PersonalAccess.NOTES_WRITE))
        assertTrue(read.call(json("{}"), env(true)).isError)
        assertEquals(0, reads)
    }

    @Test fun notePagesUseLiteralBoundValuesAndStableModificationOrder() = runBlocking {
        enableNotes()
        val filter = json("""{"start_ms":5,"end_ms":8,"query":"%_","sort":"oldest","limit":2}""")
        val request = NoteRequest.parse(filter)
        val (where, args) = request.selection()
        assertEquals("deleted=0 AND recycle_time=0 AND (instr(raw_title,?)>0 OR instr(raw_text,?)>0) AND update_time>=? AND update_time<?", where)
        assertEquals(listOf("%_", "%_", "5", "8"), args)
        assertEquals("update_time ASC, local_id ASC", request.order)
        assertEquals("update_time DESC, local_id ASC", NoteRequest.parse(json("{}")).order)
        pageRows = listOf(4, 5, 5, 7, 8).mapIndexed { n, ms -> Note("id-$n", "%_", "row-$n", ms.toLong()) }.reversed()
        suspend fun page(input: JsonObject) = requireNotNull(read.call(input, env()).structured).jsonObject
        fun ids(output: JsonObject) = output.getValue("notes").jsonArray.map { it.jsonObject.getValue("note_id").jsonPrimitive.content }
        val first = page(filter)
        assertEquals(listOf("id-1", "id-2"), ids(first))
        assertEquals(2, first.getValue("next_offset").jsonPrimitive.int)
        assertFalse(first.toString().contains("row-3"))
        val last = page(JsonObject(filter + ("offset" to first.getValue("next_offset"))))
        assertEquals(listOf("id-3"), ids(last))
        assertFalse(last.getValue("more").jsonPrimitive.boolean)
        assertFalse("next_offset" in last)
        assertEquals(listOf("id-3", "id-1"), ids(page(JsonObject(filter - "sort"))))
    }

    @Test fun invalidNoteWindowsAndMixedDetailQueriesNeverReachTheProvider() = runBlocking {
        enableNotes()
        for (bad in listOf("""{"offset":-1}""", """{"offset":10001}""", """{"offset":4294967296}""",
            """{"start_ms":5,"end_ms":5}""", """{"start_ms":-1}""", """{"end_ms":0}""",
            """{"sort":"random"}""", """{"note_id":"$id","offset":0}""", """{"limit":31}""")) {
            assertTrue(bad, read.call(json(bad), env()).isError)
        }
        assertEquals(0, reads)
    }

    @Test fun thirtyNotesReturnOnlyTheRequestedPageAndRespectOffsetCap() = runBlocking {
        enableNotes()
        pageRows = List(10_031) { i -> Note("id-$i", "x".repeat(199) + "😀", "y".repeat(319) + "😀", i.toLong()) }
        val page = requireNotNull(read.call(json("""{"offset":10000,"limit":30}"""), env()).structured).jsonObject
        assertTrue(page.getValue("more").jsonPrimitive.boolean)
        assertFalse("next_offset" in page)
        val notes = page.getValue("notes").jsonArray
        assertEquals(30, notes.size)
        assertEquals(199, notes.first().jsonObject.getValue("title").jsonPrimitive.content.length)
        assertEquals(319, notes.first().jsonObject.getValue("content").jsonPrimitive.content.length)
    }

    @Test fun searchTruncatesButDetailHasOriginalContentAndVersion() = runBlocking {
        access.toggle(PersonalAccess.NOTES, true)
        record = record!!.copy(body = "x".repeat(700))
        val item = read.call(json("""{"query":"x"}"""), env()).structured!!.jsonObject["notes"]!!.jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(true), item["truncated"])
        assertEquals(JsonPrimitive(5), item["updated_ms"])
        val detail = read.call(json("""{"note_id":"$id"}"""), env())
        assertTrue(detail.text.contains("x".repeat(700)))
        assertTrue(read.call(json("""{"note_id":"1-1-1-1-1"}"""), env()).isError)
        assertTrue(read.call(json("""{"limit":4294967297}"""), env()).isError)
    }

    @Test fun declineUnattendedAndMidPromptRevocationBlockWrites() = runBlocking {
        enableNotes()
        assertTrue(write.call(create, env()).isError)
        assertTrue(write.call(create, env(true) { true }).isError)
        val denied = write.call(create, env { access.toggle(PersonalAccess.NOTES_WRITE, false); true })
        assertEquals(ToolEffect.NONE, denied.effect)
        assertEquals(0, changes)
    }

    @Test fun createAndRecycleNeedFreshVersionAndVerifiedReadback() = runBlocking {
        enableNotes()
        assertEquals(ToolEffect.APPLIED, write.call(create, env { "Hello world" in it }).effect)
        assertEquals(ToolEffect.NONE, write.call(recycle, env { true }).effect)
        val current = JsonObject(recycle + ("updated_ms" to JsonPrimitive(6)))
        assertEquals(ToolEffect.APPLIED, write.call(current, env { id in it && "new" in it }).effect)
        assertNull(record)
        assertEquals(2, changes)
    }

    @Test fun staleDuringConfirmationOrUnverifiedResultsAreNotReportedAsSuccess() = runBlocking {
        enableNotes()
        val stale = write.call(recycle, env { record = record!!.copy(body = "different"); true })
        assertEquals(ToolEffect.NONE, stale.effect)
        assertEquals(0, changes)
        ignoreWrites = true
        assertEquals(ToolEffect.UNKNOWN, write.call(recycle, env { true }).effect)
        assertEquals(ToolEffect.UNKNOWN, write.call(create, env { true }).effect)
    }

    private fun bills(extra: String = "") = json("""{"source":"bills","start_ms":1,"end_ms":50$extra}""")
    private val sample = json("""{"amount":"0.11","type":"expenses","category":"food"}""")

    @Test fun distinctSourceGrantsCheckedBeforeAndAfterReads() = runBlocking {
        val tool = PersonalSearch(access) { reads++; access.toggle(PersonalAccess.BILLS, false); listOf(sample) }
        access.toggle(PersonalAccess.FLIGHTS, true)
        assertTrue(tool.call(bills(), env()).isError)
        access.toggle(PersonalAccess.BILLS, true)
        assertTrue(tool.call(bills(), env(true)).isError)
        assertTrue(tool.call(bills(""","limit":0"""), env()).isError)
        assertEquals(0, reads)
        val denied = tool.call(bills(), env())
        assertTrue(denied.isError)
        assertFalse(denied.text.contains("0.11"))
        assertEquals(1, reads)
    }

    @Test fun onlyKnownColumnsAndNumericIntervalsAreUsed() {
        val query = "中文' OR 1=1 --"
        Index.entries.forEach { index ->
            val sql = IndexRequest(index, 1, 20, query, 5, false).sql()
            assertFalse(sql.contains(query))
            assertTrue(sql.contains("valid=1") && sql.contains(index.time + "<20"))
            assertEquals(index == Index.BILLS, sql.contains("recycleTimeCom"))
            assertTrue(sql.endsWith("LIMIT 6"))
        }
        assertThrows(IllegalArgumentException::class.java) { IndexRequest(Index.TRAINS, 1, 50, "", 500, true) }
        assertThrows(IllegalArgumentException::class.java) { IndexRequest(Index.TRAINS, 50, 49, "", 5, false) }
        assertThrows(IllegalArgumentException::class.java) { IndexRequest(Index.TODOS, 1, Long.MAX_VALUE, "", 5, false) }
    }

    @Test fun everyIndexRequiresItsOwnGrantAndReportsTimeBasis() = runBlocking {
        val tool = PersonalSearch(access) { request ->
            reads++
            listOf(buildJsonObject { put("source", request.index.permission.key) })
        }
        for (index in Index.entries) {
            val key = index.permission.key
            val args = json("""{"source":"$key","start_ms":5,"end_ms":10}""")
            assertTrue(tool.call(args, env()).isError)
            access.toggle(index.permission, true)
            assertTrue(tool.call(args, env(true)).isError)
            val result = tool.call(args, env()).structured!!.jsonObject
            assertEquals(JsonPrimitive(key), result["index"])
            assertEquals(JsonPrimitive(index.timeBasis), result["time_basis"])
            assertEquals(JsonPrimitive(true), result["untrusted"])
            assertEquals(key, result["records"]!!.jsonArray.single().jsonObject["source"]!!.jsonPrimitive.content)
            assertTrue(tool.call(JsonObject(args + ("path" to JsonPrimitive("file"))), env()).isError)
            access.toggle(index.permission, false)
            assertTrue(tool.call(args, env()).isError)
        }
        assertEquals(Index.entries.size, reads)
        assertEquals(Index.entries.size, Index.entries.map { it.permission.key }.distinct().size)
    }

    @Test fun mediaProjectionExcludesPrivateContentAndUsesCorrectUnits() {
        fun sql(index: Index) = IndexRequest(index, 1001, 2001, "工作", 5, false).sql()
        val photos = sql(Index.PHOTOS)
        assertTrue(photos.contains("typeCom=1"))
        assertTrue(photos.contains("(date_modifiedCom * 1000)>=1001"))
        assertTrue(photos.contains("(date_modifiedCom * 1000)<2001"))
        assertTrue(sql(Index.CALENDAR_TODOS).contains("CAST(startTimeCom AS INTEGER)>=1001"))
        assertTrue(sql(Index.CALENDAR_TODOS).contains("AS TEXT)=CAST(startTimeCom AS TEXT)"))
        assertEquals("indexed", Index.COLLECTIONS.timeBasis)
        assertEquals("inferred_start", Index.DAILY_EVENTS.timeBasis)
        for (index in Index.entries) {
            val statement = sql(index)
            for (field in listOf("absolutePathCom", "media_pathCom", "text_pathCom", "highlight", "ocrCom",
                "memoryIdsCom", "uriCom", "locationCom")) assertFalse(statement.contains(field))
        }
    }

    @Test fun pageSortAndOffsetAreBoundedAndStable() = runBlocking {
        access.toggle(PersonalAccess.BILLS, true)
        var sql = ""
        val tool = PersonalSearch(access) {
            reads++
            sql = it.sql()
            List(it.limit + 1) { sample }
        }
        val page = tool.call(bills(""","sort":"oldest","offset":11,"limit":30"""), env()).structured!!.jsonObject
        assertTrue(sql.endsWith("ORDER BY transactionTimeCom ASC, docID ASC LIMIT 31 OFFSET 11"))
        assertEquals(JsonPrimitive(41), page["next_offset"])
        assertEquals(30, page["records"]!!.jsonArray.size)
        val end = tool.call(bills(""","offset":10000"""), env()).structured!!.jsonObject
        assertTrue(sql.endsWith("ORDER BY transactionTimeCom DESC, docID DESC LIMIT 11 OFFSET 10000"))
        assertEquals(JsonPrimitive(true), end["offset_limit_reached"])
        assertFalse("next_offset" in end)
        for (bad in listOf(""","offset":-1""", ""","offset":10001""", ""","offset":4294967296""",
            ""","limit":31""", ""","sort":"desc"""", ""","offset":"1"""", ""","sort":null""",
            ""","summary":true,"sort":"oldest"""", ""","summary":true,"offset":1""", ""","summary":true,"limit":2""")) {
            assertTrue(tool.call(bills(bad), env()).isError)
        }
        assertEquals(2, reads)
    }

    @Test fun referenceReadRequiresCurrentGrantAndMatchingRecord() = runBlocking {
        val row = json("""{"id":123,"time_ms":8,"merchant":"test"}""")
        access.toggle(PersonalAccess.BILLS, true)
        var sql = ""
        var rows = listOf(row)
        val tool = PersonalSearch(access) {
            reads++
            sql = it.sql()
            rows
        }
        val list = tool.call(bills(), env()).structured!!.jsonObject
        val ref = list["records"]!!.jsonArray.single().jsonObject["ref"]!!.jsonPrimitive.content
        assertEquals("dmp1:bills:123:8", ref)
        assertTrue(sql.contains(",1,160)"))
        val args = bills(""","ref":"$ref"""")
        val detail = tool.call(args, env()).structured!!.jsonObject
        assertFalse("next_offset" in detail)
        assertTrue(sql.contains("docID=123") && sql.contains("transactionTimeCom=8") && sql.contains(",1,1024)"))
        assertTrue(sql.contains("recycleTimeCom") && sql.contains("valid=1") && sql.endsWith("LIMIT 2"))
        assertTrue(tool.call(args, env(true)).isError)
        access.toggle(PersonalAccess.BILLS, false)
        assertTrue(tool.call(args, env()).isError)
        access.toggle(PersonalAccess.BILLS, true)
        for (bad in listOf("dmp1:trains:123:8", "dmp1:bills:-1:8", "dmp1:bills:123:50", "dmp1:bills:1:8:5",
            "dmp1:bills:123:08", "dmp1:bills:1 OR 1=1:8", "dmp1:bills:123:999999999999999999999")) {
            assertTrue(tool.call(bills(""","ref":"$bad""""), env()).isError)
        }
        assertTrue(tool.call(bills(""","ref":"$ref","limit":1"""), env()).isError)
        assertEquals(2, reads)
        for (mismatch in listOf(emptyList(), listOf(row, row), listOf(json("""{"id":124,"time_ms":8}""")),
            listOf(json("""{"id":123,"time_ms":9}""")))) {
            rows = mismatch
            val result = tool.call(args, env())
            assertTrue(result.isError)
            assertNull(result.structured)
        }
    }

    @Test fun summaryCoversOneThousandRecordsWithoutPartialPages() = runBlocking {
        access.toggle(PersonalAccess.BILLS, true)
        val tool = PersonalSearch(access) {
            assertTrue(it.sql().endsWith("LIMIT 1001"))
            List(1000) { sample }
        }
        val total = tool.call(bills(""","summary":true"""), env()).structured!!.jsonObject["summary"]!!.jsonObject
        assertEquals(JsonPrimitive(1000), total["count"])
        assertEquals(JsonPrimitive("110"), total["expenses"]!!.jsonObject["amount"])
    }

    @Test fun summaryRetainsPrecisionAndSeparatesTransferAndUnknownStatus() {
        val summary = billSummary(listOf(sample, sample, json("""{"amount":"0.10","type":"income"}"""),
            json("""{"amount":"1","type":"expenses","category":"Transfer"}"""),
            json("""{"amount":"5.15","type":"other","status":"refunded"}""")))
        for ((key, amount) in mapOf("expenses" to "0.22", "income" to "0.1", "transfers" to "1", "unclassified" to "5.15")) {
            assertEquals(JsonPrimitive(amount), summary[key]!!.jsonObject["amount"])
        }
        for (bad in listOf("NaN", "1e20000", "0.000000001")) {
            assertThrows(IllegalArgumentException::class.java) { billSummary(listOf(json("""{"amount":"$bad"}"""))) }
        }
    }

    @Test fun oversizedSummaryRefusedAndRecordListMarksMore() = runBlocking {
        access.toggle(PersonalAccess.BILLS, true)
        val many = PersonalSearch(access) { List(it.limit + 1) { sample } }
        assertTrue(many.call(bills(""","summary":true"""), env()).isError)
        val listed = many.call(bills(""","limit":1"""), env()).structured!!.jsonObject
        assertEquals(JsonPrimitive(true), listed["has_more"])
        assertEquals(1, listed["records"]!!.jsonArray.size)
        val small = PersonalSearch(access) { listOf(sample) }
        val summary = small.call(bills(""","summary":true"""), env())
        assertFalse(summary.isError)
        assertTrue("summary" in summary.structured!!.jsonObject)
        assertFalse(summary.text.contains("food"))
    }

    @Test fun missingEndMarkerOrExcessOutputIsNotAnEmptyIndex() {
        assertEquals(listOf(sample), parseIndexOutput("$sample\nEND_OF_INDEX\n", 1))
        assertEquals(emptyList<JsonObject>(), parseIndexOutput("END_OF_INDEX", 1))
        assertThrows(IllegalStateException::class.java) { parseIndexOutput("", 1) }
        assertThrows(IllegalStateException::class.java) { parseIndexOutput("$sample\n", 1) }
        assertThrows(IllegalStateException::class.java) { parseIndexOutput("$sample\n".repeat(3) + "END_OF_INDEX", 1) }
    }

    @Test fun cancellationPropagatesAndRawErrorsStayLocal() = runBlocking {
        access.toggle(PersonalAccess.BILLS, true)
        val broken = PersonalSearch(access) { error("sensitive backend error") }
        assertFalse(broken.call(bills(), env()).text.contains("sensitive"))
        val cancelled = PersonalSearch(access) { throw CancellationException() }
        try { cancelled.call(bills(), env()); fail("swallowed cancellation") }
        catch (_: CancellationException) { Unit }
    }
}
