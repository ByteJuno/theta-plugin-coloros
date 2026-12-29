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
    private var reads = 0
    private var changes = 0
    private var ignoreWrites = false
    private val notes = object : NoteStore {
        override fun find(id: String?, query: String, limit: Int): List<Note> {
            reads++
            return listOfNotNull(record).filter { (id == null || it.id == id) && query in it.body }.take(limit)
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
