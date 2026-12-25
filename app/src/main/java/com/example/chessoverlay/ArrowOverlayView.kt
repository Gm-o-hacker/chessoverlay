package com.example.chessoverlay

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class ArrowOverlayView(context: Context) : View(context) {

    var arrows: List<ArrowMove> = emptyList()
        set(value) { field = value; invalidate() }

    var isBoardFlipped: Boolean = false
        set(value) { field = value; invalidate() }

    var isAdjustMode: Boolean = false
        set(value) { field = value; invalidate() }

    // Lighter arrow for empty squares
    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 80, 210, 120)
        style = Paint.Style.STROKE
        strokeWidth = 12f
        strokeCap = Paint.Cap.ROUND
    }
    private val lightHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 80, 210, 120)
        style = Paint.Style.FILL
    }

    // Darker arrow when target square has an enemy piece (capture)
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 190, 20, 20)
        style = Paint.Style.STROKE
        strokeWidth = 16f
        strokeCap = Paint.Cap.ROUND
    }
    private val darkHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 190, 20, 20)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 0, 180, 255)
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 0, 180, 255)
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (isAdjustMode) {
            canvas.drawColor(Color.argb(50, 0, 180, 255))
            canvas.drawRect(3f, 3f, width - 3f, height - 3f, borderPaint)
            canvas.drawCircle(width - 24f, height - 24f, 22f, handlePaint)
        }

        val sqW = width / 8f
        val sqH = height / 8f

        for (m in arrows) {
            val fR = if (isBoardFlipped) 7 - m.fromRow else m.fromRow
            val fC = if (isBoardFlipped) 7 - m.fromCol else m.fromCol
            val tR = if (isBoardFlipped) 7 - m.toRow else m.toRow
            val tC = if (isBoardFlipped) 7 - m.toCol else m.toCol

            drawArrow(
                canvas,
                (fC + 0.5f) * sqW, (fR + 0.5f) * sqH,
                (tC + 0.5f) * sqW, (tR + 0.5f) * sqH,
                if (m.isCapture) darkPaint else lightPaint,
                if (m.isCapture) darkHead else lightHead
            )
        }
    }

    private fun drawArrow(
        canvas: Canvas, sx: Float, sy: Float, ex: Float, ey: Float,
        lineP: Paint, headP: Paint
    ) {
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = 38f
        val headAngle = Math.toRadians(28.0)

        canvas.drawLine(
            sx, sy,
            (ex - (headLen * 0.7f) * cos(angle)).toFloat(),
            (ey - (headLen * 0.7f) * sin(angle)).toFloat(),
            lineP
        )

        val path = Path().apply {
            moveTo(ex, ey)
            lineTo((ex - headLen * cos(angle - headAngle)).toFloat(), (ey - headLen * sin(angle - headAngle)).toFloat())
            lineTo((ex - headLen * cos(angle + headAngle)).toFloat(), (ey - headLen * sin(angle + headAngle)).toFloat())
            close()
        }
        canvas.drawPath(path, headP)
    }
}