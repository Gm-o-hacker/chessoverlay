package com.example.chessoverlay

import kotlin.math.abs
import kotlin.math.sqrt

const val N = 24   // samples per square side

/** Brightness samples of one square. hidden = pixel covered by our own arrows. */
class Square(val lum: FloatArray, val hidden: BooleanArray)

/** Pure image comparison and move matching (no Android code, so it can be unit tested). */
object MoveDetector {
    private const val CHANGED = 10f
    private const val MIN_SHAPE = 0.45f

    /** Average brightness-pattern difference; a plain colour highlight scores near 0. Null = too covered. */
    fun diff(a: Square, b: Square): Float? {
        var n = 0; var sa = 0f; var sb = 0f
        for (i in a.lum.indices) if (!a.hidden[i] && !b.hidden[i]) { n++; sa += a.lum[i]; sb += b.lum[i] }
        if (n < a.lum.size / 6) return null
        var sum = 0f
        for (i in a.lum.indices) if (!a.hidden[i] && !b.hidden[i]) sum += abs((a.lum[i] - sa / n) - (b.lum[i] - sb / n))
        return sum / n
    }

    /** How alike two outlines are (0..1), independent of square colour. */
    fun shape(a: Square, b: Square): Float {
        var ab = 0f; var aa = 0f; var bb = 0f
        for (y in 0 until N - 1) for (x in 0 until N - 1) {
            val i = y * N + x
            if (a.hidden[i] || a.hidden[i + 1] || a.hidden[i + N] ||
                b.hidden[i] || b.hidden[i + 1] || b.hidden[i + N]) continue
            val ga = abs(a.lum[i + 1] - a.lum[i]) + abs(a.lum[i + N] - a.lum[i])
            val gb = abs(b.lum[i + 1] - b.lum[i]) + abs(b.lum[i + N] - b.lum[i])
            ab += ga * gb; aa += ga * ga; bb += gb * gb
        }
        return if (aa == 0f || bb == 0f) 0f else ab / sqrt(aa * bb)
    }

    class Result(val moves: List<Move>, val changed: Int)

    /**
     * Finds the legal move (or move + quick reply) that explains the difference.
     * [before] and [now] hold 64 squares indexed by board square, not screen square.
     */
    fun detect(position: Position, before: List<Square>, now: List<Square>): Result {
        val diffs = List(64) { diff(before[it], now[it]) }
        val changed = (0..63).filter { (diffs[it] ?: 0f) > CHANGED }.toSet()
        if (changed.size < 2) return Result(emptyList(), changed.size)

        // Lower is better: unexplained squares first, then fewer moves, then shape match.
        var best: List<Move> = emptyList()
        var bestCost = Float.MAX_VALUE
        var tie = false

        fun consider(moves: List<Move>) {
            val after = HashMap<Int, Int?>()   // square -> square whose old picture it should now show
            for (m in moves) {
                val source = if (after.containsKey(m.from)) after[m.from] else m.from
                after[m.from] = null
                m.capturedSquare?.let { after[it] = null }
                after[m.to] = if (m.promotion == null) source else null
                if (m.rookFrom != null && m.rookTo != null) { after[m.rookTo] = m.rookFrom; after[m.rookFrom] = null }
            }
            val expected = moves.flatMap { it.touched() }.toSet()
            // A square that changed and changed back (A-B then B-C) need not look different.
            val required = expected.filter { after[it] != null || position.board[it] != null }
            if (required.any { diffs[it] != null && it !in changed }) return
            val extras = (changed - expected).size
            if (extras > 2) return

            var shapeSum = 0f; var count = 0
            for ((square, source) in after) {
                if (source == null) continue
                val s = shape(now[square], before[source])
                if (s < MIN_SHAPE) return
                if (position.board[square] != null && s < shape(now[square], before[square])) return
                shapeSum += s; count++
            }
            val cost = extras * 10f + moves.size + (1f - if (count == 0) 0.5f else shapeSum / count)
            if (cost < bestCost - 0.02f) { best = moves; bestCost = cost; tie = false }
            else if (abs(cost - bestCost) <= 0.02f) tie = true
        }

        for (first in position.legalMoves()) {
            if (first.from !in changed && diffs[first.from] != null) continue
            consider(listOf(first))
            val next = position.play(first)
            for (reply in next.legalMoves()) consider(listOf(first, reply))
        }
        return Result(if (tie) emptyList() else best, changed.size)
    }
}
