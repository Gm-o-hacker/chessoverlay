package com.example.chessoverlay

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.*
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat

class ChessOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var barView: View
    private lateinit var arrowView: ArrowOverlayView
    private lateinit var barParams: WindowManager.LayoutParams
    private lateinit var boardParams: WindowManager.LayoutParams

    private var selectedColor = PieceColor.WHITE
    private var selectedType: PieceType? = PieceType.KNIGHT
    private var isAdjusting = false

    private var board = createStartingBoard()
    private val boardTracker = BoardTracker()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isCapturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val screenWidth = resources.displayMetrics.widthPixels
        arrowView = ArrowOverlayView(this)
        boardParams = WindowManager.LayoutParams(
            screenWidth - 40, screenWidth - 40, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20; y = 400
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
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
            x = 20; y = 120
        }
        windowManager.addView(barView, barParams)

        setupBarButtons()
        refreshArrows()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        if (mediaProjection == null && intent != null) {
            val resultCode = intent.getIntExtra("mp_result_code", Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra("mp_data")

            if (resultCode == Activity.RESULT_OK && data != null) {
                startScreenCapture(resultCode, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        val mpManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpManager.getMediaProjection(resultCode, data)
        mediaProjection = projection

        captureThread = HandlerThread("ChessCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }
        }, captureHandler)

        val (realW, realH, density) = getRealScreenMetrics()
        imageReader = ImageReader.newInstance(realW, realH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "ChessBoardWatcher",
            realW, realH, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            captureHandler
        )

        isCapturing = true
        boardTracker.triggerRebaseline(600L)
        scheduleNextTick()
    }

    private fun scheduleNextTick() {
        if (!isCapturing) return
        captureHandler?.postDelayed({
            if (!isCapturing) return@postDelayed
            if (!isAdjusting) {
                analyzeLatestScreenFrame()
            }
            scheduleNextTick()
        }, 250L)
    }

    private fun analyzeLatestScreenFrame() {
        val reader = imageReader ?: return
        val image = reader.acquireLatestImage() ?: return
        var fullBitmap: Bitmap? = null
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val temp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            temp.copyPixelsFromBuffer(buffer)
            fullBitmap = Bitmap.createBitmap(temp, 0, 0, image.width, image.height)
            temp.recycle()

            val rect = Rect(
                boardParams.x,
                boardParams.y,
                boardParams.x + boardParams.width,
                boardParams.y + boardParams.height
            )

            val moveDetected = boardTracker.processFrame(
                fullBitmap, rect, board, arrowView.isBoardFlipped
            )
            if (moveDetected) {
                mainHandler.post { refreshArrows() }
            }
        } catch (_: Exception) {
        } finally {
            fullBitmap?.recycle()
            image.close()
        }
    }

    private fun getRealScreenMetrics(): Triple<Int, Int, Int> {
        val density = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), density)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels, dm.heightPixels, density)
        }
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
            boardTracker.triggerRebaseline()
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
                boardTracker.triggerRebaseline(400L)
                Toast.makeText(this, "Box locked — tracking moves!", Toast.LENGTH_SHORT).show()
            }
            windowManager.updateViewLayout(arrowView, boardParams)
        }

        barView.findViewById<Button>(R.id.btnFlip).setOnClickListener {
            arrowView.isBoardFlipped = !arrowView.isBoardFlipped
            boardTracker.triggerRebaseline()
        }

        barView.findViewById<Button>(R.id.btnReset).setOnClickListener {
            board = createStartingBoard()
            refreshArrows()
            boardTracker.triggerRebaseline()
            Toast.makeText(this, "Board reset to start", Toast.LENGTH_SHORT).show()
        }

        barView.findViewById<Button>(R.id.btnClose).setOnClickListener { stopSelf() }

        val btnAll = barView.findViewById<Button>(R.id.btnAll)
        val pieceButtons = mapOf(
            PieceType.PAWN   to barView.findViewById<Button>(R.id.btnPawn),
            PieceType.KNIGHT to barView.findViewById<Button>(R.id.btnKnight),
            PieceType.BISHOP to barView.findViewById<Button>(R.id.btnBishop),
            PieceType.ROOK   to barView.findViewById<Button>(R.id.btnRook),
            PieceType.QUEEN  to barView.findViewById<Button>(R.id.btnQueen),
            PieceType.KING   to barView.findViewById<Button>(R.id.btnKing)
        )

        fun selectPiece(type: PieceType?) {
            selectedType = type
            pieceButtons.forEach { (t, btn) ->
                val c = if (t == type) "#2E7D32" else "#3A3A48"
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(c))
            }
            btnAll.backgroundTintList = ColorStateList.valueOf(
                Color.parseColor(if (type == null) "#2E7D32" else "#3A3A48")
            )
            refreshArrows()
            boardTracker.triggerRebaseline()
        }

        pieceButtons.forEach { (type, btn) ->
            btn.setOnClickListener { selectPiece(type) }
        }
        btnAll.setOnClickListener { selectPiece(null) }
    }

    private fun refreshArrows() {
        val type = selectedType
        arrowView.arrows = if (type == null) {
            PieceType.values().flatMap { t ->
                ChessMoveCalculator.getMovesForSelection(board, selectedColor, t)
            }
        } else {
            ChessMoveCalculator.getMovesForSelection(board, selectedColor, type)
        }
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
            .setContentTitle("Chess Overlay Active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notif)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isCapturing = false
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()
        windowManager.removeView(barView)
        windowManager.removeView(arrowView)
    }
}