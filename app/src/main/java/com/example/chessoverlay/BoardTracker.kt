package com.example.chessoverlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs

class BoardTracker {

    private class SquareSample(
        val rawLum: FloatArray,
        val normLum: FloatArray,
        val edgeEnergy: Float
    )

    private var baseline: Array<Array<SquareSample?>>? = null
    private var prevFrame: Array<Array<SquareSample?>>? = null
    private var cooldownUntil: Long = 0L
    private var needsRebaseline: Boolean = true

    fun triggerRebaseline(delayMs: Long = 350L) {
        cooldownUntil = System.currentTimeMillis() + delayMs
        needsRebaseline = true
        prevFrame = null
    }

    fun processFrame(
        screenBitmap: Bitmap,
        boardRect: Rect,
        board: Array<Array<Piece?>>,
        isFlipped: Boolean
    ): Boolean {
        val now = System.currentTimeMillis()
        if (now < cooldownUntil) return false

        val left = boardRect.left.coerceIn(0, screenBitmap.width - 8)
        val top = boardRect.top.coerceIn(0, screenBitmap.height - 8)
        val right = boardRect.right.coerceIn(left + 8, screenBitmap.width)
        val bottom = boardRect.bottom.coerceIn(top + 8, screenBitmap.height)
        val bw = right - left
        val bh = bottom - top
        if (bw < 64 || bh < 64) return false

        val current = sampleSquares(screenBitmap, left, top, bw, bh)

        if (needsRebaseline || baseline == null) {
            baseline = current
            prevFrame = current
            needsRebaseline = false
            return false
        }

        val prev = prevFrame
        if (prev == null || maxRawDiff(current, prev) > 10f) {
            prevFrame = current
            return false
        }

        val base = baseline ?: return false
        val changed = mutableListOf<Pair<Int, Int>>()

        for (sr in 0..7) {
            for (sc in 0..7) {
                val d = diffNorm(current[sr][sc]!!, base[sr][sc]!!)
                if (d > 11f) {
                    changed.add(sr to sc)
                }
            }
        }

        if (changed.isEmpty()) return false

        var moved = false

        when (changed.size) {
            2 -> {
                moved = tryTwoSquareMove(changed[0], changed[1], current, board, isFlipped)
            }
            4 -> {
                val coords = changed.map { (sr, sc) -> toBoardCoords(sr, sc, isFlipped) }
                for (row in intArrayOf(0, 7)) {
                    val onRow = coords.filter { it.first == row }.map { it.second }.toSet()
                    if (onRow == setOf(4, 5, 6, 7)) {
                        applyMove(board, row, 4, row, 6)
                        applyMove(board, row, 7, row, 5)
                        moved = true
                        break
                    } else if (onRow == setOf(0, 2, 3, 4)) {
                        applyMove(board, row, 4, row, 2)
                        applyMove(board, row, 0, row, 3)
                        moved = true
                        break
                    }
                }
            }
            3 -> {
                val coords = changed.map { (sr, sc) -> Triple(sr, sc, toBoardCoords(sr, sc, isFlipped)) }
                val emptyDest = coords.firstOrNull { board[it.third.first][it.third.second] == null }
                val others = coords.filter { it != emptyDest }
                if (emptyDest != null && others.size == 2) {
                    val (toR, toC) = emptyDest.third
                    val first = others[0].third
                    val second = others[1].third
                    val pA = board[first.first][first.second]
                    val pB = board[second.first][second.second]
                    if (pA != null && pB != null && pA.type == PieceType.PAWN && pB.type == PieceType.PAWN) {
                        if (abs(first.second - toC) == 1 && first.first != toR) {
                            applyMove(board, first.first, first.second, toR, toC)
                            board[second.first][second.second] = null
                            moved = true
                        } else if (abs(second.second - toC) == 1 && second.first != toR) {
                            applyMove(board, second.first, second.second, toR, toC)
                            board[first.first][first.second] = null
                            moved = true
                        }
                    }
                }
            }
        }

        if (!moved && changed.size in 3..5) {
            val top2 = changed.sortedByDescending { (sr, sc) ->
                diffNorm(current[sr][sc]!!, base[sr][sc]!!)
            }.take(2)
            moved = tryTwoSquareMove(top2[0], top2[1], current, board, isFlipped)
        }

        if (moved) {
            triggerRebaseline(delayMs = 450L)
        } else {
            prevFrame = current
        }

        return moved
    }

    private fun tryTwoSquareMove(
        sq1: Pair<Int, Int>,
        sq2: Pair<Int, Int>,
        current: Array<Array<SquareSample?>>,
        board: Array<Array<Piece?>>,
        isFlipped: Boolean
    ): Boolean {
        val (sr1, sc1) = sq1
        val (sr2, sc2) = sq2
        val (r1, c1) = toBoardCoords(sr1, sc1, isFlipped)
        val (r2, c2) = toBoardCoords(sr2, sc2, isFlipped)

        val p1 = board[r1][c1]
        val p2 = board[r2][c2]

        return if (p1 != null && p2 == null) {
            applyMove(board, r1, c1, r2, c2)
            true
        } else if (p2 != null && p1 == null) {
            applyMove(board, r2, c2, r1, c1)
            true
        } else if (p1 != null && p2 != null) {
            val p1CanHitP2 = canPieceReach(board, p1, r2, c2)
            val p2CanHitP1 = canPieceReach(board, p2, r1, c1)
            if (p1CanHitP2 && !p2CanHitP1) {
                applyMove(board, r1, c1, r2, c2)
            } else if (p2CanHitP1 && !p1CanHitP2) {
                applyMove(board, r2, c2, r1, c1)
            } else {
                val e1 = current[sr1][sc1]!!.edgeEnergy
                val e2 = current[sr2][sc2]!!.edgeEnergy
                if (e1 < e2) applyMove(board, r1, c1, r2, c2) else applyMove(board, r2, c2, r1, c1)
            }
            true
        } else {
            false
        }
    }

    private fun applyMove(board: Array<Array<Piece?>>, fr: Int, fc: Int, tr: Int, tc: Int) {
        val moving = board[fr][fc] ?: return
        board[fr][fc] = null
        board[tr][tc] = if (moving.type == PieceType.PAWN && (tr == 0 || tr == 7)) {
            Piece(moving.color, PieceType.QUEEN)
        } else {
            moving
        }
    }

    private fun canPieceReach(board: Array<Array<Piece?>>, piece: Piece, tr: Int, tc: Int): Boolean {
        return ChessMoveCalculator.getMovesForSelection(board, piece.color, piece.type)
            .any { it.toRow == tr && it.toCol == tc }
    }

    private fun toBoardCoords(sr: Int, sc: Int, isFlipped: Boolean): Pair<Int, Int> {
        return if (isFlipped) (7 - sr) to (7 - sc) else sr to sc
    }

    private fun sampleSquares(bmp: Bitmap, left: Int, top: Int, bw: Int, bh: Int): Array<Array<SquareSample?>> {
        val grid = Array(8) { arrayOfNulls<SquareSample>(8) }
        val sqW = bw / 8f
        val sqH = bh / 8f
        val n = 16
        val count = n * n

        for (sr in 0..7) {
            for (sc in 0..7) {
                val x0 = left + sc * sqW + sqW * 0.2f
                val y0 = top + sr * sqH + sqH * 0.2f
                val stepX = (sqW * 0.6f) / n
                val stepY = (sqH * 0.6f) / n

                val raw = FloatArray(count)
                var sum = 0f
                var edgeSum = 0f

                for (py in 0 until n) {
                    val sy = (y0 + py * stepY).toInt().coerceIn(0, bmp.height - 1)
                    for (px in 0 until n) {
                        val sx = (x0 + px * stepX).toInt().coerceIn(0, bmp.width - 1)
                        val pixel = bmp.getPixel(sx, sy)
                        val l = 0.299f * Color.red(pixel) + 0.587f * Color.green(pixel) + 0.114f * Color.blue(pixel)
                        val idx = py * n + px
                        raw[idx] = l
                        sum += l
                        if (px > 0) edgeSum += abs(l - raw[idx - 1])
                        if (py > 0) edgeSum += abs(l - raw[idx - n])
                    }
                }

                val mean = sum / count
                val norm = FloatArray(count) { i -> raw[i] - mean }
                grid[sr][sc] = SquareSample(raw, norm, edgeSum / count)
            }
        }
        return grid
    }

    private fun diffNorm(a: SquareSample, b: SquareSample): Float {
        var sum = 0f
        for (i in a.normLum.indices) sum += abs(a.normLum[i] - b.normLum[i])
        return sum / a.normLum.size
    }

    private fun maxRawDiff(a: Array<Array<SquareSample?>>, b: Array<Array<SquareSample?>>): Float {
        var m = 0f
        for (r in 0..7) {
            for (c in 0..7) {
                var sum = 0f
                val ra = a[r][c]!!.rawLum
                val rb = b[r][c]!!.rawLum
                for (i in ra.indices) sum += abs(ra[i] - rb[i])
                val d = sum / ra.size
                if (d > m) m = d
            }
        }
        return m
    }
}