package com.example.chessoverlay

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.*
import android.widget.Button
import android.widget.TextView
import androidx.core.app.NotificationCompat

class ChessOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var barView: View
    private lateinit var arrowView: ArrowOverlayView
    private lateinit var barParams: WindowManager.LayoutParams
    private lateinit var boardParams: WindowManager.LayoutParams

    private var selectedColor = PieceColor.WHITE
    private var selectedType = PieceType.KNIGHT
    private var isAdjusting = false

    // Initial board state (next step: auto-update via MediaProjection screen capture)
    private var board = createStartingBoard()

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Click-Through Arrow Overlay
        val screenWidth = resources.displayMetrics.widthPixels
        arrowView = ArrowOverlayView(this)
        boardParams = WindowManager.LayoutParams(
            screenWidth - 40, screenWidth - 40, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 400
        }
        windowManager.addView(arrowView, boardParams)

        var bInitX = 0; var bInitY = 0; var bInitW = 0
        var bTouchX = 0f; var bTouchY = 0f; var resizing = false
        arrowView.setOnTouchListener { v, event ->
            if (!isAdjusting) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bInitX = boardParams.x; bInitY = boardParams.y; bInitW = boardParams.width
                    bTouchX = event.rawX; bTouchY = event.rawY
                    resizing = (event.x > v.width - 90 && event.y > v.height - 90)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - bTouchX).toInt()
                    val dy = (event.rawY - bTouchY).toInt()
                    if (resizing) {
                        val size = maxOf(300, bInitW + dx)
                        boardParams.width = size
                        boardParams.height = size
                    } else {
                        boardParams.x = bInitX + dx
                        boardParams.y = bInitY + dy
                    }
                    windowManager.updateViewLayout(arrowView, boardParams)
                    true
                }
                else -> false
            }
        }

        // 2. Floating Control Bar
        val themedContext = ContextThemeWrapper(
            this,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        barView = LayoutInflater.from(themedContext).inflate(R.layout.layout_control_bar, null)
        barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40; y = 140
        }
        windowManager.addView(barView, barParams)

        setupBarButtons()
        refreshArrows()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBarButtons() {
        val dragHandle = barView.findViewById<TextView>(R.id.btnDrag)
        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
        dragHandle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = barParams.x; initY = barParams.y
                    touchX = e.rawX; touchY = e.rawY; true
                }
                MotionEvent.ACTION_MOVE -> {
                    barParams.x = initX + (e.rawX - touchX).toInt()
                    barParams.y = initY + (e.rawY - touchY).toInt()
                    windowManager.updateViewLayout(barView, barParams); true
                }
                else -> false
            }
        }

        val btnColor = barView.findViewById<Button>(R.id.btnColor)
        btnColor.setOnClickListener {
            selectedColor = if (selectedColor == PieceColor.WHITE) PieceColor.BLACK else PieceColor.WHITE
            if (selectedColor == PieceColor.WHITE) {
                btnColor.text = "WHITE"
                btnColor.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EEEEEE"))
                btnColor.setTextColor(Color.parseColor("#111111"))
            } else {
                btnColor.text = "BLACK"
                btnColor.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#111111"))
                btnColor.setTextColor(Color.parseColor("#FFFFFF"))
            }
            refreshArrows()
        }

        val btnAdjust = barView.findViewById<Button>(R.id.btnAdjust)
        btnAdjust.setOnClickListener {
            isAdjusting = !isAdjusting
            arrowView.isAdjustMode = isAdjusting
            btnAdjust.text = if (isAdjusting) "Lock Box" else "Move Box"
            if (isAdjusting) {
                boardParams.flags = boardParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                boardParams.flags = boardParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            windowManager.updateViewLayout(arrowView, boardParams)
        }

        barView.findViewById<Button>(R.id.btnFlip).setOnClickListener {
            arrowView.isBoardFlipped = !arrowView.isBoardFlipped
        }

        barView.findViewById<Button>(R.id.btnClose).setOnClickListener { stopSelf() }

        val pieceButtons = mapOf(
            PieceType.PAWN   to barView.findViewById<Button>(R.id.btnPawn),
            PieceType.KNIGHT to barView.findViewById<Button>(R.id.btnKnight),
            PieceType.BISHOP to barView.findViewById<Button>(R.id.btnBishop),
            PieceType.ROOK   to barView.findViewById<Button>(R.id.btnRook),
            PieceType.QUEEN  to barView.findViewById<Button>(R.id.btnQueen),
            PieceType.KING   to barView.findViewById<Button>(R.id.btnKing)
        )

        fun selectPiece(type: PieceType) {
            selectedType = type
            pieceButtons.forEach { (t, btn) ->
                val color = if (t == type) "#2E7D32" else "#3A3A48"
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(color))
            }
            refreshArrows()
        }

        pieceButtons.forEach { (type, btn) ->
            btn.setOnClickListener { selectPiece(type) }
        }
    }

    private fun refreshArrows() {
        arrowView.arrows = ChessMoveCalculator.getMovesForSelection(board, selectedColor, selectedType)
    }

    private fun createStartingBoard(): Array<Array<Piece?>> {
        val b = Array(8) { arrayOfNulls<Piece>(8) }
        val backRank = listOf(
            PieceType.ROOK, PieceType.KNIGHT, PieceType.BISHOP, PieceType.QUEEN,
            PieceType.KING, PieceType.BISHOP, PieceType.KNIGHT, PieceType.ROOK
        )
        for (c in 0..7) {
            b[0][c] = Piece(PieceColor.BLACK, backRank[c])
            b[1][c] = Piece(PieceColor.BLACK, PieceType.PAWN)
            b[6][c] = Piece(PieceColor.WHITE, PieceType.PAWN)
            b[7][c] = Piece(PieceColor.WHITE, backRank[c])
        }
        return b
    }

    private fun startForegroundNotification() {
        val channelId = "chess_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "Chess Overlay", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Chess Overlay Running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        windowManager.removeView(barView)
        windowManager.removeView(arrowView)
    }
}