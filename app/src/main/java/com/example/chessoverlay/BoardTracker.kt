package com.example.chessoverlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import kotlin.math.abs

/**
 * Hands over the board picture once it has stopped changing.
 * All calls must come from the capture thread.
 */
class BoardTracker {
    private var latest: List<Square>? = null
    private var lastChange = 0L
    private var ignoreUntil = 0L

    fun reset() {
        latest = null
        pause(400L)
    }

    /** Skip briefly, e.g. while our arrows are being redrawn. */
    fun pause(ms: Long) {
        ignoreUntil = SystemClock.uptimeMillis() + ms
    }

    /** Call only when Android delivers a new frame. */
    fun onFrame(screen: Bitmap, board: Rect, mask: Bitmap?) {
        val frame = sample(screen, board, mask) ?: return
        val old = latest
        latest = frame
        if (old == null || (0..63).any { changed(old[it], frame[it]) }) {
            lastChange = SystemClock.uptimeMillis()
        }
    }

    /** Call on every tick: a still screen sends no new frames. Squares are in screen order. */
    fun settled(): List<Square>? {
        val now = SystemClock.uptimeMillis()
        return if (now < ignoreUntil || now - lastChange < 300L) null else latest
    }

    private fun changed(a: Square, b: Square): Boolean {
        var sum = 0f
        var n = 0
        for (i in 0 until N * N) if (!a.hidden[i] && !b.hidden[i]) { sum += abs(a.lum[i] - b.lum[i]); n++ }
        return n > 0 && sum / n > 6f
    }

    private fun sample(bmp: Bitmap, board: Rect, mask: Bitmap?): List<Square>? {
        if (board.width() < 64 || board.left < 0 || board.top < 0 ||
            board.right > bmp.width || board.bottom > bmp.height) return null
        val pixels = IntArray(board.width() * board.height())
        bmp.getPixels(pixels, 0, board.width(), board.left, board.top, board.width(), board.height())
        val sqW = board.width() / 8f
        val sqH = board.height() / 8f
        return List(64) { square ->
            val lum = FloatArray(N * N)
            val hidden = BooleanArray(N * N)
            for (py in 0 until N) for (px in 0 until N) {
                val x = ((square % 8 + 0.12f + 0.76f * px / N) * sqW).toInt()
                val y = ((square / 8 + 0.12f + 0.76f * py / N) * sqH).toInt()
                val p = pixels[y * board.width() + x]
                lum[py * N + px] = 0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)
                if (mask != null && x < mask.width && y < mask.height) {
                    hidden[py * N + px] = Color.alpha(mask.getPixel(x, y)) > 0
                }
            }
            Square(lum, hidden)
        }
    }
}
