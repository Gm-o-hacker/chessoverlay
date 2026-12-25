package com.example.chessoverlay

import kotlin.math.abs

enum class PieceColor { WHITE, BLACK; fun other() = if (this == WHITE) BLACK else WHITE }
enum class PieceType { PAWN, KNIGHT, BISHOP, ROOK, QUEEN, KING }
data class Piece(val color: PieceColor, val type: PieceType)

/** Squares are row * 8 + col. Row 0 is Black's back rank, col 0 is the a-file. */
data class Move(
    val from: Int, val to: Int,
    val capturedSquare: Int? = null,
    val rookFrom: Int? = null, val rookTo: Int? = null,
    val promotion: PieceType? = null
) {
    /** Every square whose contents change on screen. */
    fun touched(): Set<Int> = setOfNotNull(from, to, capturedSquare, rookFrom, rookTo)
    override fun toString() = name(from) + "-" + name(to)
    private fun name(s: Int) = "${'a' + s % 8}${8 - s / 8}"
}

/** Immutable position, so Undo is just keeping the previous one. */
class Position(
    val board: List<Piece?>,
    val turn: PieceColor,
    private val unmoved: Set<Int>,      // home squares of kings/rooks that never moved
    private val enPassant: Int?
) {
    fun withTurn(color: PieceColor) = Position(board, color, unmoved, null)

    /** Standard notation, e.g. Nf3, exd5, O-O, e8=Q+. */
    fun notation(m: Move): String {
        val piece = board[m.from]!!
        fun file(s: Int) = "${'a' + s % 8}"
        fun rank(s: Int) = "${8 - s / 8}"
        var text = if (m.rookFrom != null) {
            if (m.to % 8 == 6) "O-O" else "O-O-O"
        } else {
            val capture = if (m.capturedSquare != null) "x" else ""
            val prefix = if (piece.type == PieceType.PAWN) {
                if (capture.isEmpty()) "" else file(m.from)
            } else {
                val rivals = legalMoves(piece.color).filter {
                    it.to == m.to && it.from != m.from && board[it.from] == piece
                }
                val which = when {
                    rivals.isEmpty() -> ""
                    rivals.none { it.from % 8 == m.from % 8 } -> file(m.from)
                    rivals.none { it.from / 8 == m.from / 8 } -> rank(m.from)
                    else -> file(m.from) + rank(m.from)
                }
                (if (piece.type == PieceType.KNIGHT) "N" else piece.type.name.take(1)) + which
            }
            val promo = m.promotion?.let { "=" + if (it == PieceType.KNIGHT) "N" else it.name.take(1) } ?: ""
            prefix + capture + file(m.to) + rank(m.to) + promo
        }
        val after = play(m)
        if (after.inCheck(after.turn)) text += if (after.legalMoves().isEmpty()) "#" else "+"
        return text
    }

    companion object {
        /** A position read from the screen; castling is assumed if king and rook are at home. */
        fun fromScan(board: List<Piece?>, turn: PieceColor) =
            Position(board, turn, setOf(0, 4, 7, 56, 60, 63), null)

        fun plausible(board: List<Piece?>) = PieceColor.values().all { color ->
            board.count { it?.color == color } <= 16 &&
                board.count { it == Piece(color, PieceType.KING) } == 1
        }

        fun start(): Position {
            val back = listOf(PieceType.ROOK, PieceType.KNIGHT, PieceType.BISHOP, PieceType.QUEEN,
                PieceType.KING, PieceType.BISHOP, PieceType.KNIGHT, PieceType.ROOK)
            val b = MutableList<Piece?>(64) { null }
            for (c in 0..7) {
                b[c] = Piece(PieceColor.BLACK, back[c])
                b[8 + c] = Piece(PieceColor.BLACK, PieceType.PAWN)
                b[48 + c] = Piece(PieceColor.WHITE, PieceType.PAWN)
                b[56 + c] = Piece(PieceColor.WHITE, back[c])
            }
            return Position(b, PieceColor.WHITE, setOf(0, 4, 7, 56, 60, 63), null)
        }

        private val KNIGHT = listOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
        private val DIAGONAL = listOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
        private val STRAIGHT = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)

        private fun offset(s: Int, dr: Int, dc: Int): Int? {
            val r = s / 8 + dr
            val c = s % 8 + dc
            return if (r in 0..7 && c in 0..7) r * 8 + c else null
        }
    }

    /** Fully legal moves: a move may never leave your own king in check. */
    fun legalMoves(color: PieceColor = turn): List<Move> =
        (0..63).filter { board[it]?.color == color }
            .flatMap { pseudoMoves(it) }
            .filter { !play(it).inCheck(color) }

    fun play(m: Move): Position {
        val b = board.toMutableList()
        val piece = b[m.from]!!
        m.capturedSquare?.let { b[it] = null }
        b[m.from] = null
        b[m.to] = m.promotion?.let { Piece(piece.color, it) } ?: piece
        if (m.rookFrom != null && m.rookTo != null) {
            b[m.rookTo] = b[m.rookFrom]
            b[m.rookFrom] = null
        }
        val ep = if (piece.type == PieceType.PAWN && abs(m.to - m.from) == 16) (m.from + m.to) / 2 else null
        return Position(b, piece.color.other(), unmoved - m.touched(), ep)
    }

    fun inCheck(color: PieceColor): Boolean {
        val king = board.indexOfFirst { it?.color == color && it.type == PieceType.KING }
        return king >= 0 && attacked(king, color.other())
    }

    private fun attacked(square: Int, by: PieceColor): Boolean {
        fun at(dr: Int, dc: Int, vararg types: PieceType): Boolean {
            val p = offset(square, dr, dc)?.let { board[it] } ?: return false
            return p.color == by && p.type in types
        }
        val pawnRow = if (by == PieceColor.WHITE) 1 else -1
        if (at(pawnRow, -1, PieceType.PAWN) || at(pawnRow, 1, PieceType.PAWN)) return true
        if (KNIGHT.any { at(it.first, it.second, PieceType.KNIGHT) }) return true
        if ((DIAGONAL + STRAIGHT).any { at(it.first, it.second, PieceType.KING) }) return true
        fun ray(dirs: List<Pair<Int, Int>>, type: PieceType) = dirs.any { (dr, dc) ->
            var s = offset(square, dr, dc)
            while (s != null && board[s] == null) s = offset(s, dr, dc)
            val p = s?.let { board[it] }
            p != null && p.color == by && (p.type == type || p.type == PieceType.QUEEN)
        }
        return ray(DIAGONAL, PieceType.BISHOP) || ray(STRAIGHT, PieceType.ROOK)
    }

    private fun pseudoMoves(from: Int): List<Move> {
        val piece = board[from] ?: return emptyList()
        val moves = mutableListOf<Move>()

        fun add(to: Int): Boolean {
            val target = board[to]
            if (target == null) { moves.add(Move(from, to)); return true }
            if (target.color != piece.color) moves.add(Move(from, to, capturedSquare = to))
            return false
        }
        fun steps(dirs: List<Pair<Int, Int>>) =
            dirs.forEach { (dr, dc) -> offset(from, dr, dc)?.let { add(it) } }
        fun slide(dirs: List<Pair<Int, Int>>) = dirs.forEach { (dr, dc) ->
            var s = offset(from, dr, dc)
            while (s != null && add(s)) s = offset(s, dr, dc)
        }

        when (piece.type) {
            PieceType.KNIGHT -> steps(KNIGHT)
            PieceType.BISHOP -> slide(DIAGONAL)
            PieceType.ROOK -> slide(STRAIGHT)
            PieceType.QUEEN -> slide(DIAGONAL + STRAIGHT)
            PieceType.KING -> {
                steps(DIAGONAL + STRAIGHT)
                addCastling(from, piece.color, moves)
            }
            PieceType.PAWN -> {
                val dir = if (piece.color == PieceColor.WHITE) -1 else 1
                val startRow = if (piece.color == PieceColor.WHITE) 6 else 1
                fun push(to: Int, captured: Int? = null) {
                    if (to / 8 == 0 || to / 8 == 7) {
                        listOf(PieceType.QUEEN, PieceType.ROOK, PieceType.BISHOP, PieceType.KNIGHT).forEach {
                            moves.add(Move(from, to, capturedSquare = captured, promotion = it))
                        }
                    } else moves.add(Move(from, to, capturedSquare = captured))
                }
                val one = offset(from, dir, 0)
                if (one != null && board[one] == null) {
                    push(one)
                    val two = offset(from, 2 * dir, 0)
                    if (from / 8 == startRow && two != null && board[two] == null) push(two)
                }
                for (dc in listOf(-1, 1)) {
                    val to = offset(from, dir, dc) ?: continue
                    val target = board[to]
                    if (target != null && target.color != piece.color) push(to, to)
                    else if (to == enPassant && piece.color == turn) push(to, to - dir * 8)
                }
            }
        }
        return moves
    }

    private fun addCastling(from: Int, color: PieceColor, moves: MutableList<Move>) {
        val home = if (color == PieceColor.WHITE) 60 else 4
        if (from != home || home !in unmoved || attacked(home, color.other())) return
        fun ownRook(s: Int) = s in unmoved && board[s] == Piece(color, PieceType.ROOK)
        fun safe(s: Int) = board[s] == null && !attacked(s, color.other())
        if (ownRook(home + 3) && safe(home + 1) && safe(home + 2))
            moves.add(Move(home, home + 2, rookFrom = home + 3, rookTo = home + 1))
        if (ownRook(home - 4) && safe(home - 1) && safe(home - 2) && board[home - 3] == null)
            moves.add(Move(home, home - 2, rookFrom = home - 4, rookTo = home - 1))
    }
}
