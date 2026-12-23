package com.owo.tik

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OWO's ears: hears the preview's own sound a moment before the speaker does and works out how lively it is and where the beat falls.
 * Only the preview uses it; downloads never come through here. No Android in this file, so it can be tried on a computer.
 */
class Groove {
    private companion object {
        const val N = 512; const val HOP = 256; const val RING = 2048; const val ENV = 512
    }
    // ---- what OWO asks for: one entry per hop, looked up by the moment that is audible now
    private val atUs = LongArray(RING); private val rBeats = DoubleArray(RING); private val rMood = FloatArray(RING); private val rSure = FloatArray(RING); private val rHit = FloatArray(RING); private val rBpm = FloatArray(RING)
    @Volatile private var head = 0
    class Now { var beats = 0.0; var mood = 0f; var sure = 0f; var hit = 0f; var bpm = 0f }

    /** fills [o] for the moment [us]; false = nothing heard around then */
    fun at(us: Long, o: Now): Boolean {
        val h = head; var i = h - 1; val stop = maxOf(0, h - RING + 8)
        while (i >= stop && atUs[i and (RING - 1)] > us) i--
        if (i < stop || us - atUs[i and (RING - 1)] > 400_000) return false
        val a = i and (RING - 1); o.mood = rMood[a]; o.sure = rSure[a]; o.hit = rHit[a]; o.bpm = rBpm[a]
        o.beats = rBeats[a] + (us - atUs[a]) / 60e6 * rBpm[a]
        return true
    }

    // ---- listening
    private var step = 4; private var ch = 2; private var fps = 43f; private var rate = 44100
    private val win = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }
    private val buf = FloatArray(N); private var fill = 0; private var acc = 0f; private var accN = 0; private var usAtFill = 0L
    private val re = FloatArray(N); private val im = FloatArray(N); private var last = FloatArray(N / 2 + 1)
    private val env = FloatArray(ENV); private var n = 0L           // onset strength per hop
    private var mean = 0f; private var frames = 0
    private var heard = 0; private var drums = 0f; private var kicks = 0f; private var gain = 0f                    // the feel: survives a jump in the song

    fun format(sampleRate: Int, channels: Int) { rate = sampleRate; ch = channels.coerceAtLeast(1); step = (sampleRate / 11025f + 0.5f).toInt().coerceAtLeast(1); fps = sampleRate.toFloat() / step / HOP; clear() }
    /** a jump in the song: forget the beat, keep the feel */
    fun clear() { fill = 0; acc = 0f; accN = 0; n = 0; env.fill(0f); score.fill(0f); sure = 0f; frames = 0; last.fill(0f); head = 0 }

    /** 16-bit sound that will be heard from [us] on */
    fun hear(b: java.nio.ShortBuffer, us: Long) {
        val total = b.remaining() / ch; var p = b.position()
        for (i in 0 until total) {
            var s = 0f; for (c in 0 until ch) s += b.get(p++)
            acc += s
            if (++accN == step) {
                buf[fill++] = acc / (32768f * ch * step); acc = 0f; accN = 0
                if (fill == N) { hop(us + i * 1_000_000L / rate); System.arraycopy(buf, HOP, buf, 0, N - HOP); fill = N - HOP }
            }
        }
    }

    private fun hop(us: Long) {
        var e = 0f
        for (i in 0 until N) { re[i] = buf[i] * win[i]; im[i] = 0f; if (i >= HOP) e += buf[i] * buf[i] }
        fft()
        gain += (sqrt(e / HOP) - gain) * maxOf(1f / (6f * fps), 1f / (heard + 1)); val g = 20f * 0.18f / (gain + 0.004f)     // a quiet copy feels the same as a loud one
        var rise = 0
        var lo = 0f; var all = 0f
        for (i in 0..N / 2) { val v = ln(1f + g * sqrt(re[i] * re[i] + im[i] * im[i])); val d = v - last[i]; last[i] = v; if (d > 0.7f) rise++; if (d > 0) { all += d; if (i in 1..8) lo += d } }
        heard++; if (frames++ == 0) { all = 0f; lo = 0f; rise = 0 }
        val on = 2f * lo + 0.3f * all
        mean += (on - mean) * maxOf(1f / (1.5f * fps), 1f / frames)
        // how it feels: how often drums land (a jump across the whole range, or deep down), over about 5 s, quicker at the start.
        // Not loudness: a quiet copy of a party song is still a party song
        val a = maxOf(1f / (5f * fps), 1f / (heard + fps))
        drums += ((if (rise > 100) 1f else 0f) - drums) * a; kicks += ((if (lo > 6f) 1f else 0f) - kicks) * a
        env[(n and (ENV - 1).toLong()).toInt()] = maxOf(0f, on - mean); n++
        if (n % 16L == 0L && n > fps * 2.5f) tempo()
        beats += bpm / 60.0 / fps + pull
        val i = head and (RING - 1)
        atUs[i] = us; rBeats[i] = beats; rMood[i] = mood(); rSure[i] = sure; rBpm[i] = bpm; rHit[i] = (((on / (mean + 0.5f)) - 1.6f) / 2.5f).coerceIn(0f, 1f); head++
    }
    /** 0 = a sad, still song; about 0.5 = a steady groove; 1 = a party */
    private fun mood() = ((drums + 0.35f * kicks - 0.035f) / 0.065f).coerceIn(0f, 1f)

    // ---- the beat
    private val grid = FloatArray(72) { 60f * Math.pow(2.0, it / 48.0).toFloat() }                 // 60 to 170 beats a minute
    private val score = FloatArray(grid.size); private val ac = FloatArray(ENV / 2 + 2); private val e2 = FloatArray(ENV)
    var bpm = 100f; private set
    var sure = 0f; private set
    private var beats = 0.0; private var pull = 0.0

    private fun tempo() {
        val len = min(n, (ENV - 1).toLong()).toInt().coerceAtMost((fps * 9).toInt())
        for (i in 0 until len) e2[i] = env[((n - len + i) and (ENV - 1).toLong()).toInt()]
        var m = 0f; for (i in 0 until len) m += e2[i]; m /= len
        for (i in 0 until len) e2[i] = min(e2[i], 6f * m) - m                                        // one loud bang must not run the show
        val max = min(ac.size - 2, len * 3 / 4)
        for (l in 0..max) { var s = 0f; for (i in l until len) s += e2[i] * e2[i - l]; ac[l] = s / (len - l) }
        val z = ac[0] + 1e-6f; var best = 0; var raw = 0f
        for (g in grid.indices) {
            val p = 60f * fps / grid[g]; var s = 0f; var w = 0f
            for (k in 1..4) { val x = p * k; if (x > max - 1) break; val j = x.toInt(); val f = x - j
                val v = maxOf(ac[j] * (1 - f) + ac[j + 1] * f, if (k > 1) maxOf(ac[j], ac[j + 1]) else 0f); val u = WK[k]; s += v * u; w += u }
            val oct = ln(grid[g] / 105f) / 0.6931f
            val v = (if (w > 0) s / w / z else 0f) * exp(-0.5f * oct * oct / (0.75f * 0.75f))
            score[g] = score[g] * 0.88f + v * 0.12f
            if (score[g] > score[best]) best = g
        }
        val got = grid[best]
        // fine pitch of the peak between grid steps
        if (abs(got / bpm - 1f) > 0.03f) { if (score[best] > 1.08f * at(bpm)) bpm = got } else bpm += (got - bpm) * 0.15f
        sure += (((at(bpm) / (1e-4f + rmsScore())) - 1.2f).coerceIn(0f, 1f) * (at(bpm) * 6f).coerceIn(0f, 1f) - sure) * 0.25f
        // where in the beat are we: slide a comb over the last few beats
        val p = 60f * fps / bpm; val q = 24; var bs = -1e9f; var bi = 0
        for (o in 0 until q) { var s = 0f; var w = 1f; var x = len - 1 - p * o / q
            for (k in 0 until 8) { if (x < 1) break; val j = x.toInt(); s += w * (e2[j] + 0.5f * (e2[j - 1] + (if (j + 1 < len) e2[j + 1] else 0f))); w *= 0.9f; x -= p }
            if (s > bs) { bs = s; bi = o } }
        var err = bi.toDouble() / q - (beats - floor(beats)); err -= Math.rint(err)
        pull = err * 0.35 / 16
    }
    private fun at(b: Float): Float { val i = (ln(b / 60f) / 0.6931f * 48f + 0.5f).toInt().coerceIn(0, score.size - 1); return score[i] }
    private fun rmsScore(): Float { var s = 0f; for (v in score) s += abs(v); return s / score.size }
    private val WK = floatArrayOf(0f, 1f, 0.9f, 0.6f, 0.9f)

    private val bits = 9; private val cs = FloatArray(N / 2) { cos(2 * PI * it / N).toFloat() }; private val sn = FloatArray(N / 2) { sin(2 * PI * it / N).toFloat() }
    private fun fft() {
        for (i in 0 until N) { val j = Integer.reverse(i) ushr (32 - bits); if (j > i) { val t = re[i]; re[i] = re[j]; re[j] = t } }
        var len = 2
        while (len <= N) { val h = len / 2; val st = N / len; var i = 0
            while (i < N) { for (k in 0 until h) { val c = cs[k * st]; val s = -sn[k * st]; val a = i + k; val b = a + h
                val xr = re[b] * c - im[b] * s; val xi = re[b] * s + im[b] * c; re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi }; i += len }
            len *= 2 }
    }
}
