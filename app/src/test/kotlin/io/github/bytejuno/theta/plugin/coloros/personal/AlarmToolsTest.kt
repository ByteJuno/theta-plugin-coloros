package io.github.bytejuno.theta.plugin.coloros.personal

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AlarmToolsTest {
    private val access = AccessStore(object : PluginPrefs {
        val data = mutableMapOf<String, String>()
        override fun get(key: String) = data[key]
        override fun put(key: String, value: String?) { if (value == null) remove(key) else data[key] = value }
        override fun remove(key: String) { data.remove(key) }
    })
    private val alarm = ClockAlarm(42, 8, 5, false, "Office", 31, "original")
    private var current: ClockAlarm? = alarm
    private var reads = 0
    private val writes = mutableListOf<String>()
    private var ignore = false
    private var replace = false
    private var broken = false
    private val clock = object : ClockStore {
        override fun list(): List<ClockAlarm> {
            reads++
            check(!broken || writes.isEmpty())
            return listOfNotNull(alarm.copy(id = 100, enabled = true, label = "Gym"), current)
        }
        override fun changeTime(id: Long, hour: Int, minute: Int) {
            check(id == 42L)
            writes += "time"
            if (!ignore) current = current!!.copy(hour = hour, minute = minute, enabled = true, uuid = if (replace) "other" else "original")
        }
        override fun switch(id: Long, enabled: Boolean) {
            check(id == 42L)
            writes += if (enabled) "on" else "off"
            if (!ignore) current = current!!.copy(enabled = enabled)
        }
        override fun delete(id: Long) {
            check(id == 42L)
            writes += "delete"
            if (!ignore) current = null
        }
    }
    private fun env(background: Boolean = false, accept: (String) -> Boolean = { true }) =
        ToolEnv("run", "session", "call", background, { _, _ -> }, onInput = { prompt, _ ->
            buildJsonObject { put("confirm", accept(prompt)) }
        })
    private val read = AlarmTool(access, clock, false)
    private val write = AlarmTool(access, clock, true)
    private fun enable() {
        access.toggle(PersonalAccess.ALARMS, true)
        access.toggle(PersonalAccess.ALARMS_WRITE, true)
    }
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val edit = json("""{"action":"time","alarm_id":"42","hour":6,"minute":39}""")
    private val delete = json("""{"action":"delete","alarm_id":"42"}""")
    private val on = json("""{"action":"enable","alarm_id":"42"}""")
    private val off = json("""{"action":"disable","alarm_id":"42"}""")

    @Test fun requiresSeparateReadWriteGrantsAndAttendedSession() = runBlocking {
        assertTrue(read.call(json("{}"), env()).isError)
        assertThrows(IllegalStateException::class.java) { access.toggle(PersonalAccess.ALARMS_WRITE, true) }
        enable()
        assertTrue(read.call(json("{}"), env(true)).isError)
        assertTrue(write.call(delete, env(true)).isError)
        access.toggle(PersonalAccess.ALARMS, false)
        access.toggle(PersonalAccess.ALARMS, true)
        assertTrue(write.call(delete, env()).isError)
        assertEquals(0, reads)
    }

    @Test fun listSortsPaginatesAndFiltersWithoutInternalIdentifiers() = runBlocking {
        enable()
        val result = read.call(json("""{"limit":1}"""), env())
        val doc = result.structured!!.jsonObject
        assertEquals(JsonPrimitive(1), doc["next_offset"])
        assertEquals(alarm.json(), doc["alarms"]!!.jsonArray.single())
        assertFalse("original" in result.text)
        val next = read.call(json("""{"offset":1,"limit":1}"""), env())
        assertTrue("Gym" in next.text && "Office" !in next.text)
        val filtered = read.call(json("""{"enabled":false,"query":"office","hour":8,"minute":5}"""), env())
        assertTrue("Office" in filtered.text && "Gym" !in filtered.text)
        assertEquals(ToolEffect.NONE, filtered.effect)
    }

    @Test fun rejectsAmbiguousTargetsUnknownFieldsAndOutOfRangeValues() = runBlocking {
        enable()
        for (args in listOf("""{"limit":4294967297}""", """{"enabled":"false"}""", """{"offset":-1}""", """{"label":"x"}""")) {
            assertTrue(read.call(json(args), env()).isError)
        }
        for (args in listOf("""{"alarm_id":"042"}""", """{"alarm_id":42}""", """{"action":"delete"}""",
            """{"hour":24}""", """{"minute":60}""", """{"minute":"1"}""", """{"hour":-1}""")) {
            assertTrue(write.call(JsonObject(edit + json(args)), env()).isError)
        }
        assertTrue(write.call(JsonObject(edit - "hour"), env()).isError)
        assertTrue(writes.isEmpty())
    }

    @Test fun editRestoresDisabledStateAndPresentsActualTime() = runBlocking {
        enable()
        val result = write.call(edit, env { prompt ->
            listOf("08:05", "06:39", "Office", "42", "周一、二、三、四、五", "恢复停用").all { it in prompt }
        })
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertEquals(listOf("time", "off"), writes)
        assertEquals(alarm.copy(hour = 6, minute = 39), current)
    }

    @Test fun noOpDoesNotPromptOrDispatchAndEnableDisableWork() = runBlocking {
        enable()
        assertEquals(ToolEffect.NONE, write.call(off, env { error("prompted") }).effect)
        assertEquals(ToolEffect.APPLIED, write.call(on, env()).effect)
        assertEquals(ToolEffect.APPLIED, write.call(off, env()).effect)
        assertEquals(listOf("on", "off"), writes)
    }

    @Test fun declineChangedOrRevokedTargetsDoNotDispatch() = runBlocking {
        enable()
        assertTrue(write.call(delete, env { false }).isError)
        assertTrue(write.call(delete, env { current = alarm.copy(uuid = "other"); true }).isError)
        assertTrue(write.call(edit, env { access.toggle(PersonalAccess.ALARMS, false); true }).isError)
        assertTrue(writes.isEmpty())
    }

    @Test fun verifiedDeletionRequiresExplicitConfirmation() = runBlocking {
        enable()
        assertEquals(ToolEffect.APPLIED, write.call(delete, env { "永久删除" in it && "Office" in it }).effect)
        assertNull(current)
        assertEquals(ToolEffect.NONE, write.call(delete, env()).effect)
        assertEquals(listOf("delete"), writes)
    }

    @Test fun unverifiableMutationsAreUnknown() = runBlocking {
        enable()
        ignore = true
        assertEquals(ToolEffect.UNKNOWN, write.call(delete, env()).effect)
        assertEquals(ToolEffect.UNKNOWN, write.call(edit, env()).effect)
        ignore = false
        broken = true
        assertEquals(ToolEffect.NONE, write.call(on, env()).effect)
        writes.clear()
        assertEquals(ToolEffect.UNKNOWN, write.call(on, env()).effect)
    }

    @Test fun neverDisableAReplacementAlarm() = runBlocking {
        enable()
        replace = true
        assertEquals(ToolEffect.UNKNOWN, write.call(edit, env()).effect)
        assertEquals(listOf("time"), writes)
    }

    @Test fun rejectsMalformedOrDuplicateRowsEvenWhenVerifyingDelete() {
        fun decode(ids: LongArray?, hours: IntArray? = intArrayOf(8)) =
            clockRows(ids, hours, intArrayOf(5), booleanArrayOf(false), arrayOf("Office"), intArrayOf(31), arrayOf("original"))
        assertEquals(listOf(alarm), decode(longArrayOf(42)))
        assertThrows(IllegalStateException::class.java) { decode(null) }
        assertThrows(IllegalStateException::class.java) { decode(longArrayOf(42, 42)) }
        assertThrows(IllegalStateException::class.java) { decode(longArrayOf(42), null) }
        assertThrows(IllegalStateException::class.java) { decode(longArrayOf(42), intArrayOf(24)) }
        assertThrows(IllegalStateException::class.java) { decode(longArrayOf()) }
        assertTrue(clockRows(longArrayOf(), null, null, null, null, null, null).isEmpty())
    }
}
