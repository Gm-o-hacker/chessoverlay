package com.example.chessoverlay

enum class PieceColor { WHITE, BLACK }
enum class PieceType { PAWN, KNIGHT, BISHOP, ROOK, QUEEN, KING }

data class Piece(val color: PieceColor, val type: PieceType)

data class ArrowMove(
    val fromRow: Int, val fromCol: Int,
    val toRow: Int, val toCol: Int,
    val isCapture: Boolean
)

object ChessMoveCalculator {

    fun getMovesForSelection(
        board: Array<Array<Piece?>>,
        selectedColor: PieceColor,
        selectedType: PieceType
    ): List<ArrowMove> {
        val arrows = mutableListOf<ArrowMove>()
        for (r in 0..7) {
            for (c in 0..7) {
                val piece = board[r][c] ?: continue
                if (piece.color == selectedColor && piece.type == selectedType) {
                    arrows.addAll(getPieceMoves(board, r, c, piece))
                }
            }
        }
        return arrows
    }

    private fun getPieceMoves(
        board: Array<Array<Piece?>>,
        r: Int, c: Int,
        piece: Piece
    ): List<ArrowMove> {
        val moves = mutableListOf<ArrowMove>()
        fun inBounds(row: Int, col: Int) = row in 0..7 && col in 0..7

        fun addSliding(dirs: Array<IntArray>) {
            for (d in dirs) {
                var nr = r + d[0]
                var nc = c + d[1]
                while (inBounds(nr, nc)) {
                    val target = board[nr][nc]
                    if (target == null) {
                        moves.add(ArrowMove(r, c, nr, nc, isCapture = false))
                    } else {
                        if (target.color != piece.color) {
                            moves.add(ArrowMove(r, c, nr, nc, isCapture = true))
                        }
                        break
                    }
                    nr += d[0]
                    nc += d[1]
                }
            }
        }

        when (piece.type) {
            PieceType.KNIGHT -> {
                val jumps = arrayOf(
                    intArrayOf(-2, -1), intArrayOf(-2, 1),
                    intArrayOf(-1, -2), intArrayOf(-1, 2),
                    intArrayOf(1, -2),  intArrayOf(1, 2),
                    intArrayOf(2, -1),  intArrayOf(2, 1)
                )
                for (j in jumps) {
                    val nr = r + j[0]
                    val nc = c + j[1]
                    if (inBounds(nr, nc)) {
                        val target = board[nr][nc]
                        if (target == null) {
                            moves.add(ArrowMove(r, c, nr, nc, isCapture = false))
                        } else if (target.color != piece.color) {
                            moves.add(ArrowMove(r, c, nr, nc, isCapture = true))
                        }
                    }
                }
            }
            PieceType.BISHOP -> addSliding(arrayOf(intArrayOf(-1,-1), intArrayOf(-1,1), intArrayOf(1,-1), intArrayOf(1,1)))
            PieceType.ROOK   -> addSliding(arrayOf(intArrayOf(-1,0), intArrayOf(1,0), intArrayOf(0,-1), intArrayOf(0,1)))
            PieceType.QUEEN  -> addSliding(arrayOf(
                intArrayOf(-1,-1), intArrayOf(-1,1), intArrayOf(1,-1), intArrayOf(1,1),
                intArrayOf(-1,0), intArrayOf(1,0), intArrayOf(0,-1), intArrayOf(0,1)
            ))
            PieceType.KING -> {
                for (dr in -1..1) {
                    for (dc in -1..1) {
                        if (dr == 0 && dc == 0) continue
                        val nr = r + dr
                        val nc = c + dc
                        if (inBounds(nr, nc)) {
                            val target = board[nr][nc]
                            if (target == null) {
                                moves.add(ArrowMove(r, c, nr, nc, isCapture = false))
                            } else if (target.color != piece.color) {
                                moves.add(ArrowMove(r, c, nr, nc, isCapture = true))
                            }
                        }
                    }
                }
            }
            PieceType.PAWN -> {
                val dir = if (piece.color == PieceColor.WHITE) -1 else 1
                val startRow = if (piece.color == PieceColor.WHITE) 6 else 1
                if (inBounds(r + dir, c) && board[r + dir][c] == null) {
                    moves.add(ArrowMove(r, c, r + dir, c, isCapture = false))
                    if (r == startRow && board[r + 2 * dir][c] == null) {
                        moves.add(ArrowMove(r, c, r + 2 * dir, c, isCapture = false))
                    }
                }
                for (dc in intArrayOf(-1, 1)) {
                    val nr = r + dir
                    val nc = c + dc
                    if (inBounds(nr, nc)) {
                        val target = board[nr][nc]
                        if (target != null && target.color != piece.color) {
                            moves.add(ArrowMove(r, c, nr, nc, isCapture = true))
                        }
                    }
                }
            }
        }
        return moves
    }
}