package com.samge.bitrans

import com.samge.bitrans.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpeechTest {
    @Test fun routeBothWaysAndPreserveFixedTargets() {
        assertEquals("ja", translationTarget(BILINGUAL, "zh"))
        assertEquals("zh", translationTarget(BILINGUAL, "ja"))
        assertEquals("ko", translationTarget("ko", "ja"))
    }

    @Test fun mixedAndShortTurns() {
        val d = Direction()
        assertEquals("ja", d.source("今日はいい天気ですね", "zh", true))
        assertEquals("ja", d.source("東京", "en", true))
        assertEquals("zh", d.source("我们今天学习カタカナ", "ja", true))
        assertEquals("ja", d.source("はい", "en", false))
        assertEquals("zh", d.source("AI", "", true))
        assertEquals("ja", d.source("東京", "ja", true))
        assertEquals("zh", d.source("谢谢", "ja", true))
    }

    @Test fun idleDoesNotCommitAndStopDrainsOnce() {
        val b = SpeechBuffer(SpeechSettings())
        val frame = FloatArray(512)
        repeat(4000) { b.append(frame, 512, false) }
        assertFalse(b.full())
        assertNull(b.finish())
        b.append(frame, 512, true)
        assertEquals(8960, b.finish()!!.size)
        assertNull(b.finish())
    }

    @Test fun naturalClosureTrimsOnlyExcessSilence() {
        val b = SpeechBuffer(SpeechSettings())
        repeat(100) { b.append(FloatArray(512), 512, it < 99) }
        assertEquals(51200 - 11200, b.finish(closed = true)!!.size)
    }

    @Test fun continuousSpeechAcrossWraps() {
        val b = SpeechBuffer(SpeechSettings())
        var next = 0
        var ends = 0
        repeat(5000) {
            b.append(FloatArray(512) { (next++).toFloat() }, 512, true)
            if (b.full()) {
                val pcm = b.finish(forced = true)!!
                assertEquals(ends, pcm.first().toInt())
                assertEquals(next - 1, pcm.last().toInt())
                assertTrue(pcm.size in 320000..320511)
                ends = next - 5120
            }
        }
        assertEquals(ends, b.finish()!!.first().toInt())
    }

    @Test fun boundaryDeduplication() {
        assertEquals("に行く", trimOverlap("東京。", "東京に行く"))
        assertEquals("好朋友", trimOverlap("你好", "好朋友"))
    }

    @Test fun settingsMigrationAndBounds() {
        assertEquals(SpeechSettings(), SpeechSettings.read(JSONObject()))
        val custom = SpeechSettings(65, 1200, 15, 80)
        assertEquals(custom, SpeechSettings.read(custom.json()))
        assertEquals(25, SpeechSettings.read(JSONObject().put("maximum", 9000)).maximum)
    }
}
