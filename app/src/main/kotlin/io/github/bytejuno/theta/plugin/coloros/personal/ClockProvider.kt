package io.github.bytejuno.theta.plugin.coloros.personal

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import kotlinx.serialization.json.*

internal data class ClockAlarm(
    val id: Long, val hour: Int, val minute: Int, val enabled: Boolean, val label: String,
    val repeatMask: Int?, val uuid: String?,
) {
    fun json() = buildJsonObject {
        put("alarm_id", id.toString())
        put("hour", hour)
        put("minute", minute)
        put("enabled", enabled)
        put("label", label)
        repeatMask?.let { put("repeat_mask", it) }
    }
}

internal interface ClockStore {
    fun list(): List<ClockAlarm>
    fun changeTime(id: Long, hour: Int, minute: Int)
    fun switch(id: Long, enabled: Boolean)
    fun delete(id: Long)
}

// A missing ID array is ambiguous after a deletion. Never accept it as proof of an empty list.
internal fun clockRows(
    ids: LongArray?, hours: IntArray?, minutes: IntArray?, states: BooleanArray?,
    labels: Array<String>?, masks: IntArray?, uuids: Array<String>?,
): List<ClockAlarm> {
    val count = checkNotNull(ids).size
    check(count <= 1024 && ids.distinct().size == count)
    if (count == 0) {
        check(listOfNotNull(hours?.size, minutes?.size, states?.size, labels?.size, masks?.size, uuids?.size).all { it == 0 })
        return emptyList()
    }
    check(hours != null && minutes != null && states != null)
    check(listOfNotNull(hours.size, minutes.size, states.size, labels?.size, masks?.size, uuids?.size).all { it == count })
    return ids.indices.map { i ->
        val label = labels?.get(i).orEmpty()
        check(ids[i] > 0 && hours[i] in 0..23 && minutes[i] in 0..59 && label.length <= 512)
        ClockAlarm(ids[i], hours[i], minutes[i], states[i], label, masks?.get(i), uuids?.get(i))
    }
}

/** Calls the clock service as the current app and user. Never edit the alarm database. */
internal class ClockProvider(private val resolver: ContentResolver) : ClockStore {
    private fun invoke(method: String, id: Long? = null, args: Bundle.() -> Unit = {}): Bundle {
        val extras = Bundle().apply {
            if (id != null) putLong("alarm_id", id)
            args()
        }
        val result = checkNotNull(resolver.call(Uri.parse("content://com.oplus.alarmclock.ai"), method, null, extras))
        check(result.getInt("result", -1) == 1)
        return result
    }

    override fun list() = invoke("get_alarm_list").run {
        clockRows(getLongArray("alarm_id_list"), getIntArray("alarm_hour_list"), getIntArray("alarm_min_list"),
            getBooleanArray("alarm_state_list"), getStringArray("alarm_label_list"),
            getIntArray("alarm_repeat_set_list"), getStringArray("alarm_uuid_list"))
    }

    override fun changeTime(id: Long, hour: Int, minute: Int) {
        invoke("update_alarm", id) {
            putInt("alarm_hour", hour)
            putInt("alarm_minute", minute)
        }
    }

    override fun switch(id: Long, enabled: Boolean) {
        if (enabled) invoke("enable_alarm", id)
        else invoke("close_alarm", id) { putInt("close_type", 1) }
    }

    override fun delete(id: Long) { invoke("delete_alarm", id) }
}
