package com.samge.bitrans.core

import org.json.JSONObject

const val BILINGUAL = "zh-ja"

data class SpeechSettings(
    val sensitivity: Int = 55,
    val silence: Int = 1000,
    val maximum: Int = 20,
    val minimum: Int = 160,
) {
    val threshold get() = 1f - sensitivity / 100f

    fun json() = JSONObject().put("sensitivity", sensitivity).put("silence", silence)
        .put("maximum", maximum).put("minimum", minimum)

    companion object {
        fun read(o: JSONObject) = SpeechSettings(
            o.optInt("sensitivity", 55).coerceIn(30, 70),
            o.optInt("silence", 1000).coerceIn(600, 1600),
            o.optInt("maximum", 20).coerceIn(15, 25),
            o.optInt("minimum", 160).coerceIn(80, 400),
        )
    }
}

fun translationTarget(mode: String, source: String) = when {
    mode != BILINGUAL -> mode
    source == "ja" -> "zh"
    else -> "ja"
}

class Direction {
    private var last: String? = null

    fun source(text: String, tag: String, final: Boolean): String {
        val kana = text.count { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' || it in 'ｦ'..'ﾝ' }
        val han = text.count { it in '一'..'鿿' }
        val chinese = text.count { it in "这吗们没说个为还对请谢里语学习听讲时过来么开让问样" }
        val detected = when (tag.lowercase()) {
            "ja", "jp" -> "ja"
            "zh", "yue" -> "zh"
            else -> null
        }
        val lang = when {
            chinese >= 2 && han > kana -> "zh"
            kana >= 2 && (kana * 2 >= han || detected != "zh") -> "ja"
            chinese > 0 && kana == 0 -> "zh"
            kana > 0 && han <= 1 -> "ja"
            else -> detected ?: (if (kana > 0) "ja" else last) ?: "zh"
        }
        if (final && (kana > 0 || chinese > 0 || han >= 4)) last = lang
        return lang
    }
}

// Sample clock, bounded PCM history. Silence before speech never counts
// towards the hard limit. Silero signals onset after minimum ms of speech.
class SpeechBuffer(private val settings: SpeechSettings) {
    private val limit = settings.maximum * 16000
    private val ring = FloatArray(limit + 512)
    private var end = 0L
    private var start = -1L
    private var floor = 0L
    private var previewAt = 0L
    var overlap = false
        private set

    fun append(frame: FloatArray, n: Int, active: Boolean) {
        val pos = (end % ring.size).toInt()
        val count = minOf(n, ring.size - pos)
        frame.copyInto(ring, pos, 0, count)
        if (count < n) frame.copyInto(ring, 0, count, n)
        end += n
        if (active && start < 0) {
            start = maxOf(floor, end - (settings.minimum + 400) * 16)
            if (start > floor) overlap = false
            previewAt = start + 19200
        }
    }

    fun full() = start >= 0 && end - start >= limit

    fun preview(): FloatArray? {
        if (start < 0 || end < previewAt) return null
        previewAt = end + maxOf(19200L, (end - start) / 5)
        return copy(end)
    }

    fun finish(closed: Boolean = false, forced: Boolean = false): FloatArray? {
        if (start < 0) return null
        val until = if (closed) end - (settings.silence - 300) * 16 else end
        val result = copy(until.coerceIn(start, end))
        floor = if (forced) end - 5120 else until
        overlap = forced
        start = -1
        return result.takeIf { it.isNotEmpty() }
    }

    private fun copy(until: Long): FloatArray {
        val result = FloatArray((until - start).toInt())
        val pos = (start % ring.size).toInt()
        val count = minOf(result.size, ring.size - pos)
        ring.copyInto(result, 0, pos, pos + count)
        if (count < result.size) ring.copyInto(result, count, 0, result.size - count)
        return result
    }
}

fun trimOverlap(previous: String, current: String): String {
    val tail = previous.trimEnd { !it.isLetterOrDigit() }
    for (n in minOf(5, tail.length, current.length) downTo 2) {
        if (tail.endsWith(current.take(n))) return current.drop(n).trimStart { it in "，、。 " }
    }
    return current
}
