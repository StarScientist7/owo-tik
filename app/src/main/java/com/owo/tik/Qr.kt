package com.owo.tik

import kotlin.math.abs

/** A small QR maker for TIK's own short links (up to 53 letters, 29x29 squares). No Android in this file, so it can be tried on a computer. */
object Qr {
    const val SIZE = 29                                  // version 3, level L: 55 data bytes + 15 repair bytes in one block
    private const val DATA = 55; private const val FIX = 15; const val MAX = 53
    private val exp = IntArray(512); private val log = IntArray(256)
    init { var x = 1; for (i in 0 until 255) { exp[i] = x; log[x] = i; x = x shl 1; if (x > 255) x = x xor 0x11D }; for (i in 255 until 512) exp[i] = exp[i - 255] }
    private fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]

    /** rows of dark (true) and light squares, or null when [text] is too long */
    fun of(text: String): Array<BooleanArray>? {
        val t = text.toByteArray(); if (t.size > MAX) return null
        // ---- the bytes: "plain bytes" mark, length, text, padding, then the repair bytes
        val bits = ArrayList<Boolean>(); fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits += (v shr i) and 1 == 1 }
        put(4, 4); put(t.size, 8); for (b in t) put(b.toInt() and 0xFF, 8); put(0, minOf(4, DATA * 8 - bits.size)); while (bits.size % 8 != 0) bits += false
        var pad = 0xEC; while (bits.size < DATA * 8) { put(pad, 8); pad = pad xor (0xEC xor 0x11) }
        val d = IntArray(DATA) { i -> (0 until 8).fold(0) { a, k -> a * 2 + if (bits[i * 8 + k]) 1 else 0 } }
        var gen = intArrayOf(1); for (i in 0 until FIX) { val g = IntArray(gen.size + 1); for (j in gen.indices) { g[j] = g[j] xor gen[j]; g[j + 1] = g[j + 1] xor mul(gen[j], exp[i]) }; gen = g }
        val rem = IntArray(FIX); for (b in d) { val f = b xor rem[0]; for (i in 0 until FIX - 1) rem[i] = rem[i + 1]; rem[FIX - 1] = 0; for (i in 0 until FIX) rem[i] = rem[i] xor mul(gen[i + 1], f) }
        val all = d + rem

        // ---- the fixed squares
        val m = Array(SIZE) { BooleanArray(SIZE) }; val set = Array(SIZE) { BooleanArray(SIZE) }
        fun dot(r: Int, c: Int, on: Boolean) { if (r in 0 until SIZE && c in 0 until SIZE) { m[r][c] = on; set[r][c] = true } }
        for ((r0, c0) in listOf(0 to 0, 0 to SIZE - 7, SIZE - 7 to 0)) for (r in -1..7) for (c in -1..7) {
            val ring = maxOf(abs(r - 3), abs(c - 3)); dot(r0 + r, c0 + c, ring != 2 && ring != 4) }
        for (r in -2..2) for (c in -2..2) dot(22 + r, 22 + c, maxOf(abs(r), abs(c)) != 1)
        for (i in 8 until SIZE - 8) { dot(6, i, i % 2 == 0); dot(i, 6, i % 2 == 0) }
        fun format(mask: Int, to: Array<BooleanArray>) {
            val v = (1 shl 3) or mask; var e = v shl 10; for (i in 4 downTo 0) if ((e shr (i + 10)) and 1 == 1) e = e xor (0x537 shl i)
            val f = ((v shl 10) or e) xor 0x5412; fun b(i: Int) = (f shr i) and 1 == 1
            for (i in 0..5) to[i][8] = b(i); to[7][8] = b(6); to[8][8] = b(7); to[8][7] = b(8); for (i in 9..14) to[8][14 - i] = b(i)
            for (i in 0..7) to[8][SIZE - 1 - i] = b(i); for (i in 8..14) to[SIZE - 15 + i][8] = b(i); to[SIZE - 8][8] = true
        }
        for (i in 0..8) { set[8][i] = true; set[i][8] = true }; for (i in 0..7) { set[8][SIZE - 1 - i] = true; set[SIZE - 1 - i][8] = true }

        // ---- the text, zigzag from the bottom right
        var i = 0; var up = true; var c = SIZE - 1
        while (c > 0) { if (c == 6) c--
            for (k in 0 until SIZE) { val r = if (up) SIZE - 1 - k else k
                for (cc in intArrayOf(c, c - 1)) if (!set[r][cc]) { m[r][cc] = i < all.size * 8 && (all[i / 8] shr (7 - i % 8)) and 1 == 1; i++ } }
            up = !up; c -= 2 }

        // ---- the pattern on top that leaves the fewest confusing shapes
        fun mask(k: Int, r: Int, c: Int) = when (k) { 0 -> (r + c) % 2; 1 -> r % 2; 2 -> c % 3; 3 -> (r + c) % 3; 4 -> (r / 2 + c / 3) % 2; 5 -> r * c % 2 + r * c % 3
            6 -> (r * c % 2 + r * c % 3) % 2; else -> ((r + c) % 2 + r * c % 3) % 2 } == 0
        return (0..7).map { k -> Array(SIZE) { r -> BooleanArray(SIZE) { c -> m[r][c] xor (!set[r][c] && mask(k, r, c)) } }.also { format(k, it) } }.minByOrNull { bad(it) }
    }

    private fun bad(q: Array<BooleanArray>): Int {
        var n = 0
        for (flip in 0..1) for (a in 0 until SIZE) {
            fun at(b: Int) = if (flip == 0) q[a][b] else q[b][a]
            var run = 1; for (b in 1..SIZE) if (b < SIZE && at(b) == at(b - 1)) run++ else { if (run >= 5) n += run - 2; run = 1 }
            for (b in 0..SIZE - 11) for (s in listOf("10111010000", "00001011101")) if (s.indices.all { at(b + it) == (s[it] == '1') }) n += 40
        }
        for (r in 0 until SIZE - 1) for (c in 0 until SIZE - 1) if (q[r][c] == q[r][c + 1] && q[r][c] == q[r + 1][c] && q[r][c] == q[r + 1][c + 1]) n += 3
        return n + abs(q.sumOf { l -> l.count { it } } * 20 / (SIZE * SIZE) - 10) * 10
    }
}
