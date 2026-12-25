package com.example.chessoverlay

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class ArrowMove(
    val fromRow: Int, val fromCol: Int,
    val toRow: Int, val toCol: Int,
    val isCapture: Boolean
)

class ArrowOverlayView(context: Context) : View(context) {

    var arrows: List<ArrowMove> = emptyList()
        set(value) { field = value; redraw() }

    var isBoardFlipped: Boolean = false
        set(value) { field = value; redraw() }

    var isAdjustMode: Boolean = false
        set(value) { field = value; invalidate() }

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

    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 190, 20, 20)
        style = Paint.Style.STROKE
        strokeWidth = 16f
        strokeCap = Paint.Cap.ROUND
    }
    private val darkHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 190, 20, 20)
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

    /** Where we draw, so the tracker can ignore those pixels in the screen capture. */
    @Volatile var mask: Bitmap? = null
        private set
    var onMaskChanged: () -> Unit = {}

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = redraw()

    private fun redraw() {
        invalidate()
        if (width <= 0 || height <= 0) return
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawArrows(Canvas(bitmap))
        mask = bitmap
        onMaskChanged()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (isAdjustMode) {
            canvas.drawColor(Color.argb(50, 0, 180, 255))
            // Grid to line up with the real board squares
            for (i in 1..7) {
                canvas.drawLine(i * width / 8f, 0f, i * width / 8f, height.toFloat(), gridPaint)
                canvas.drawLine(0f, i * height / 8f, width.toFloat(), i * height / 8f, gridPaint)
            }
            canvas.drawRect(3f, 3f, width - 3f, height - 3f, borderPaint)
            canvas.drawCircle(width - 24f, height - 24f, 22f, handlePaint)
        } else {
            drawArrows(canvas)
        }
    }

    private fun drawArrows(canvas: Canvas) {
        val sqW = width / 8f
        val sqH = height / 8f
        lightPaint.strokeWidth = sqW * 0.07f
        darkPaint.strokeWidth = sqW * 0.09f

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
        val headLen = width / 8f * 0.26f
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

    private val gridPaint = Paint().apply {
        color = Color.argb(170, 0, 180, 255)
        strokeWidth = 2f
    }
}
