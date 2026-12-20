// Modified for the Maxlife-God/BiTrans Chinese-Japanese classroom edition.
package com.samge.bitrans.core

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.k2fsa.sherpa.onnx.Vad

class MicListener(
    private val context: android.content.Context,
    private val settings: SpeechSettings,
    private val onError: (String) -> Unit,
    private val onSegment: (samples: FloatArray, overlap: Boolean) -> Unit,
    private val onPartial: (samples: FloatArray, overlap: Boolean) -> Unit,
    private val onPartialLevel: (level: Float) -> Unit = {},
    /** called when the mic is silenced by the system (concurrent capture) or fails to open */
    private val onSilenced: () -> Unit = {},
    /**
     * Pluggable recorder: read one block of ~window 16k-mono samples into pcmBuf
     * (already downsampled); return count, 0 when暂时无数据, or -1 to end.
     * Default = device microphone; playback capture injects its own.
     */
    private val externalRecorder: ((pcmBuf: ShortArray, window: Int) -> Int)? = null,
) {
    private val TAG = "MicListener"
    private val SAMPLE_RATE = 16000

    private val SOURCES = listOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        MediaRecorder.AudioSource.CAMCORDER,
    )

    private val SILENT_ALERT_WINDOWS = (4 * SAMPLE_RATE / 512)

    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({
            try {
                val vad = AsrEngine.createVad(context, settings)
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                    capture(vad)
                } finally {
                    vad.release()
                }
            } catch (e: Exception) {
                onError(e.message ?: "录音失败")
            }
        }, "mic-stream").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun capture(vad: Vad) {
        val window = 512
        if (externalRecorder != null) {
            Log.i(TAG, "recorder started (external capture source)")
            runPipeline(vad, window) { pcmBuf -> externalRecorder.invoke(pcmBuf, window) }
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, SAMPLE_RATE * 2)
        var record: AudioRecord? = null
        var usedSource = -1
        for (src in SOURCES) {
            val r = try {
                AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
            } catch (_: IllegalArgumentException) {
                continue
            }
            if (r.state == AudioRecord.STATE_INITIALIZED) {
                record = r
                usedSource = src
                break
            }
            r.release()
        }
        if (record == null) {
            Log.e(TAG, "AudioRecord init failed for all sources")
            onError("无法打开麦克风")
            running = false
            return
        }
        Log.i(TAG, "recorder started with source=$usedSource")
        val rec = record
        try {
            rec.startRecording()
            runPipeline(vad, window) { pcmBuf -> rec.read(pcmBuf, 0, window) }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }
    }

    private fun runPipeline(
        vad: Vad,
        window: Int,
        reader: (ShortArray) -> Int,
    ) {
        val pcmBuf = ShortArray(window)
        val floatWin = FloatArray(window)
        val audio = SpeechBuffer(settings)
        var silentWindows = 0

        fun submit(closed: Boolean = false, forced: Boolean = false) {
            val overlap = audio.overlap
            audio.finish(closed, forced)?.let { onSegment(it, overlap) }
        }

        try {
            while (running) {
                val n = reader(pcmBuf)
                if (n < 0) {
                    if (running) onError("录音已中断 ($n)")
                    break
                }
                if (n == 0) continue
                var sum = 0.0
                var allZero = true
                for (i in 0 until n) {
                    val v = pcmBuf[i] / 32768.0f
                    floatWin[i] = v
                    sum += (v.toDouble() * v.toDouble())
                    if (pcmBuf[i].toInt() != 0) allZero = false
                }
                val rms = kotlin.math.sqrt(sum / n).toFloat()
                onPartialLevel(rms)
                if (allZero) {
                    silentWindows++
                    if (silentWindows == SILENT_ALERT_WINDOWS) {
                        Log.w(TAG, "capture silenced (all-zero ~4s)")
                        onSilenced()
                    }
                } else {
                    if (silentWindows >= SILENT_ALERT_WINDOWS) Log.i(TAG, "capture audio restored")
                    silentWindows = 0
                }
                vad.acceptWaveform(if (n == window) floatWin else floatWin.copyOf(n))
                audio.append(floatWin, n, vad.isSpeechDetected())
                when {
                    !vad.empty() -> {
                        vad.pop()
                        submit(closed = true)
                    }
                    audio.full() -> {
                        submit(forced = true)
                        vad.reset()
                    }
                    else -> audio.preview()?.let { onPartial(it, audio.overlap) }
                }
            }
        } finally {
            submit()
        }
    }

    fun stop() {
        running = false
        thread?.join()
        thread = null
    }
}
