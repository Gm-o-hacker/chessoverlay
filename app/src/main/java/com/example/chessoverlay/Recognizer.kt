package com.example.chessoverlay

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs

const val N = 24   // samples per square side

/** Brightness samples of one square. hidden = pixel covered by our own arrows. */
class Square(val lum: FloatArray, val hidden: BooleanArray) {
    /** Pixels belonging to a piece: whatever the square colour cannot reach from the edge. */
    val body: BooleanArray by lazy {
        val corners = ArrayList<Float>()
        for (y in 0 until N) for (x in 0 until N) {
            if ((x < 4 || x >= N - 4) && (y < 4 || y >= N - 4) && !hidden[y * N + x]) corners.add(lum[y * N + x])
        }
        corners.sort()
        val background = if (corners.isEmpty()) 128f else corners[corners.size / 2]
        val reached = BooleanArray(N * N)
        val queue = IntArray(N * N)
        var end = 0
        fun visit(i: Int) {
            if (!reached[i] && (hidden[i] || abs(lum[i] - background) <= 18f)) {
                reached[i] = true
                queue[end++] = i
            }
        }
        for (k in 0 until N) { visit(k); visit((N - 1) * N + k); visit(k * N); visit(k * N + N - 1) }
        var head = 0
        while (head < end) {
            val i = queue[head++]
            if (i % N > 0) visit(i - 1)
            if (i % N < N - 1) visit(i + 1)
            if (i >= N) visit(i - N)
            if (i < N * (N - 1)) visit(i + N)
        }
        BooleanArray(N * N) { !reached[it] && !hidden[it] }
    }

    /** Selection dots are small; even a pawn covers much more. */
    val occupied: Boolean by lazy { body.count { it } > 0.16f * hidden.count { !it } }
}

class Template(val piece: Piece, val square: Square)

/** Recognises pieces using pictures learned from a starting position (no Android code). */
object Recognizer {
    private fun distance(a: Square, b: Square): Float {
        var sum = 0f; var n = 0
        for (i in 0 until N * N) {
            if (a.hidden[i] || b.hidden[i] || (!a.body[i] && !b.body[i])) continue
            sum += if (a.body[i] && b.body[i]) abs(a.lum[i] - b.lum[i]) else 90f
            n++
        }
        return if (n == 0) Float.MAX_VALUE else sum / n
    }

    /** [screen] holds 64 squares as seen on screen. The result is indexed by board square. */
    fun read(screen: List<Square>, templates: List<Template>, flipped: Boolean): List<Piece?> =
        List(64) { i ->
            val square = screen[if (flipped) 63 - i else i]
            if (!square.occupied) null else templates.minByOrNull { distance(square, it.square) }?.piece
        }

    /** If the screen shows a starting position, returns whether Black is at the bottom, else null. */
    fun startingSide(screen: List<Square>): Boolean? {
        if ((0..63).any { screen[it].occupied != (it < 16 || it >= 48) }) return null
        fun brightness(range: IntRange) = range.map { s ->
            val q = screen[s]
            (0 until N * N).filter { q.body[it] }.map { q.lum[it] }.average()
        }.average()
        return brightness(48..63) < brightness(0..15)
    }

    fun learn(screen: List<Square>, flipped: Boolean): List<Template> {
        val start = Position.start().board
        return (0..63).mapNotNull { i ->
            start[i]?.let { Template(it, screen[if (flipped) 63 - i else i]) }
        }
    }

    fun save(templates: List<Template>, out: DataOutputStream) {
        out.writeInt(templates.size)
        for (t in templates) {
            out.writeInt(t.piece.color.ordinal)
            out.writeInt(t.piece.type.ordinal)
            for (i in 0 until N * N) { out.writeFloat(t.square.lum[i]); out.writeBoolean(t.square.hidden[i]) }
        }
    }

    fun load(input: DataInputStream): List<Template> = List(input.readInt()) {
        val piece = Piece(PieceColor.values()[input.readInt()], PieceType.values()[input.readInt()])
        val lum = FloatArray(N * N)
        val hidden = BooleanArray(N * N)
        for (i in 0 until N * N) { lum[i] = input.readFloat(); hidden[i] = input.readBoolean() }
        Template(piece, Square(lum, hidden))
    }
}

/** Keeps the position in step with what is seen on the board. */
class Follower(var position: Position, private var turnKnown: Boolean) {

    class Step(val before: Position, val move: Move)

    private fun cost(board: List<Piece?>, seen: List<Piece?>): Int = (0..63).sumOf {
        val a = board[it]
        val b = seen[it]
        val points = if (a == b) 0 else if (a != null && b != null && a.color == b.color) 1 else 10
        points
    }

    fun differences(seen: List<Piece?>) = (0..63).count { position.board[it] != seen[it] }

    /** Returns the move(s) that explain [seen], or an empty list. */
    fun follow(seen: List<Piece?>): List<Step> {
        val current = cost(position.board, seen)
        if (current == 0) return emptyList()

        val starts = if (turnKnown) listOf(position) else listOf(position, position.withTurn(position.turn.other()))
        var best: List<Step> = emptyList()
        var bestScore = Int.MAX_VALUE
        var tie = false
        var bestBoard: List<Piece?>? = null

        fun consider(steps: List<Step>, after: Position) {
            val c = cost(after.board, seen)
            if (c > 2 || c >= current) return
            val score = c * 10 + steps.size
            if (score < bestScore) { best = steps; bestScore = score; bestBoard = after.board; tie = false }
            else if (score == bestScore && after.board != bestBoard) tie = true
        }

        for (start in starts) {
            for (first in start.legalMoves()) {
                val one = start.play(first)
                consider(listOf(Step(start, first)), one)
                for (reply in one.legalMoves()) {
                    consider(listOf(Step(start, first), Step(one, reply)), one.play(reply))
                }
            }
        }
        if (tie || best.isEmpty()) return emptyList()
        position = best.last().before.play(best.last().move)
        turnKnown = true
        return best
    }
}
