package com.owo.tik

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Lets OWO listen along: the preview's sound passes through here untouched on its way to the speaker. Preview only, never a download. */
class Ears(c: Context) : DefaultRenderersFactory(c) {
    private val groove = Groove()
    @Volatile private var posUs = C.TIME_UNSET; @Volatile private var posAt = 0L

    /** the song at the moment that is audible now; false = nothing to go by (yet) */
    fun now(o: Groove.Now): Boolean {
        val p = posUs; if (p == C.TIME_UNSET) return false
        return groove.at(p + ((System.nanoTime() - posAt) / 1000).coerceIn(0, 200_000), o)
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val real = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return object : ForwardingAudioSink(real) {
            private var able = false; private var last = C.TIME_UNSET
            override fun configure(f: Format, size: Int, map: IntArray?) {
                super.configure(f, size, map)
                able = f.pcmEncoding == C.ENCODING_PCM_16BIT && f.sampleRate > 0
                if (able) groove.format(f.sampleRate, f.channelCount)
            }
            override fun handleBuffer(b: ByteBuffer, us: Long, units: Int): Boolean {
                if (able && us != last) {                  // the same piece comes again when the speaker was full
                    last = us
                    try { groove.hear(b.asReadOnlyBuffer().order(ByteOrder.nativeOrder()).asShortBuffer(), us) }
                    catch (e: Exception) { able = false; Log.w("OwoTik", "OWO stopped listening", e) }      // the music goes on regardless
                }
                return super.handleBuffer(b, us, units)
            }
            override fun getCurrentPositionUs(ended: Boolean): Long {
                val p = super.getCurrentPositionUs(ended)
                if (p != AudioSink.CURRENT_POSITION_NOT_SET) { posUs = p; posAt = System.nanoTime() }
                return p
            }
            override fun flush() { super.flush(); last = C.TIME_UNSET; posUs = C.TIME_UNSET; groove.clear() }
        }
    }
}
