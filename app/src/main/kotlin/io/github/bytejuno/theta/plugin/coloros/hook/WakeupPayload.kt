package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Intent
import org.json.JSONObject

internal object WakeupText {
    private val voiceKeys = listOf("asr_text", "voice_text", "speech_text", "query", Intent.EXTRA_TEXT, "input_text", "text")
    private val screenKeys = listOf("ocr_text", "direct_text", Intent.EXTRA_TEXT, "text", "query")

    fun voice(read: (String) -> CharSequence?): String? = firstText(voiceKeys, 2000, read)

    fun screen(read: (String) -> CharSequence?): String? = firstText(screenKeys, 4000, read)

    private fun firstText(keys: List<String>, limit: Int, read: (String) -> CharSequence?): String? =
        keys.firstNotNullOfOrNull { key ->
            runCatching { read(key)?.toString()?.trim()?.takeIf(String::isNotEmpty)?.take(limit) }.getOrNull()
        }
}

/** A confirmed two-finger gesture can arrive before OCR has produced any text. */
internal data class DirectGesture(val text: String?) {
    companion object {
        fun isCollectActivity(name: String): Boolean = name == "com.coloros.directui.ui.CollectInfoActivity" ||
            name == "com.coloros.colordirectservice.CollectInfoActivity"

        fun extensionFrom(info: Any): String? {
            if (info.javaClass.name != "com.oplus.infocollection.data.CollectionStartInfo") return null
            return runCatching { info.javaClass.getMethod("getDirectExt").invoke(info) as? String }.getOrNull()
        }

        fun parse(extension: String, read: (String) -> CharSequence?): DirectGesture? {
            if (extension.length > 65536) return null
            val metadata = runCatching { JSONObject(extension) }.getOrNull() ?: return null
            if (!metadata.optBoolean("fingerTrigger", false)) return null
            if (metadata.optJSONObject("touchInfo")?.optDouble("fingerCount") != 2.0) return null
            val text = WakeupText.screen(read) ?: WakeupText.screen { metadata.opt(it) as? String }
            return DirectGesture(text)
        }
    }
}
