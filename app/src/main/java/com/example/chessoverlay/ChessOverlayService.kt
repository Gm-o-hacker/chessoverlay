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
import android.util.Log
import android.view.*
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

class ChessOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var barView: View
    private lateinit var arrowView: ArrowOverlayView
    private lateinit var barParams: WindowManager.LayoutParams
    private lateinit var boardParams: WindowManager.LayoutParams

    private var selectedColor = PieceColor.WHITE
    private var selectedType: PieceType? = null
    private var isAdjusting = false

    private val boardTracker = BoardTracker()

    // Game state: only touched on the capture thread.
    private var follower: Follower? = null
    private var recording = false
    private var templates: List<Template> = emptyList()
    private val notes = mutableListOf<String>()
    private var unmatchedSince = 0L

    // What the screen shows: only touched on the main thread.
    private var shownPosition: Position? = null
    private lateinit var statusView: TextView
    private lateinit var movesView: TextView
    private lateinit var startButton: Button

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

        statusView = barView.findViewById(R.id.txtStatus)
        movesView = barView.findViewById(R.id.txtMoves)
        startButton = barView.findViewById(R.id.btnStart)
        loadSaved()
        arrowView.onMaskChanged = { captureHandler?.post { boardTracker.pause(300L) } }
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
        }, 100L)
    }

    private fun resetTracker() {
        captureHandler?.post { boardTracker.reset() }
    }

    private fun analyzeLatestScreenFrame() {
        try {
            readNewFrame()
            if (!recording) return
            val screen = boardTracker.settled() ?: return
            val flipped = arrowView.isBoardFlipped
            val game = follower
            if (game == null) {
                beginGame(screen)
                return
            }
            val seen = Recognizer.read(screen, templates, flipped)
            val steps = game.follow(seen)
            if (steps.isNotEmpty()) {
                unmatchedSince = 0L
                steps.forEach { note(it.before, it.move) }
                saveNotes()
                publish(game.position, statusFor(game.position))
                return
            }
            // Lost track (several moves missed): take the board as it is now and carry on.
            if (game.differences(seen) < 4 || !Position.plausible(seen)) {
                unmatchedSince = 0L
                return
            }
            val now = SystemClock.uptimeMillis()
            if (unmatchedSince == 0L) unmatchedSince = now
            if (now - unmatchedSince > 3000L) {
                unmatchedSince = 0L
                follower = Follower(Position.fromScan(seen, game.position.turn), turnKnown = false)
                notes.add("(moves missed)")
                saveNotes()
                publish(follower!!.position, "Re-read the board after missed moves")
            }
        } catch (e: Exception) {
            Log.e("ChessOverlay", "Frame analysis failed", e)
            showStatus("Error: ${e.javaClass.simpleName}")
        }
    }

    /** First settled picture after Start: a new game, or one already in progress. */
    private fun beginGame(screen: List<Square>) {
        val startFlipped = Recognizer.startingSide(screen)
        if (startFlipped != null) {
            templates = Recognizer.learn(screen, startFlipped)
            DataOutputStream(openFileOutput("pieces.bin", MODE_PRIVATE).buffered()).use {
                Recognizer.save(templates, it)
            }
            mainHandler.post { arrowView.isBoardFlipped = startFlipped }
            follower = Follower(Position.start(), turnKnown = true)
            publish(follower!!.position, "New game. White to move")
            return
        }
        if (templates.isEmpty()) {
            showStatus("I must see one starting position first to learn these pieces. Check the box fits")
            return
        }
        val seen = Recognizer.read(screen, templates, arrowView.isBoardFlipped)
        if (!Position.plausible(seen)) {
            showStatus("Can't read the board. Check the box and Flip")
            return
        }
        follower = Follower(Position.fromScan(seen, PieceColor.WHITE), turnKnown = false)
        notes.add("(joined mid-game)")
        saveNotes()
        publish(follower!!.position, "Joined the game. Tracking from here")
    }

    private fun note(before: Position, move: Move) {
        val number = notes.count { !it.startsWith("(") } / 2 + 1
        val side = if (before.turn == PieceColor.WHITE) "" else "..."
        notes.add("$number.$side ${before.notation(move)}")
    }

    private fun saveNotes() {
        val text = notes.joinToString("\n")
        getSharedPreferences("game", MODE_PRIVATE).edit().putString("notes", text).apply()
        mainHandler.post { movesView.text = text }
    }

    private fun loadSaved() {
        val saved = getSharedPreferences("game", MODE_PRIVATE).getString("notes", "") ?: ""
        if (saved.isNotEmpty()) notes.addAll(saved.split("\n"))
        movesView.text = saved
        templates = try {
            DataInputStream(openFileInput("pieces.bin").buffered()).use { Recognizer.load(it) }
        } catch (_: IOException) {
            emptyList()
        }
    }

    private fun readNewFrame() {
        val image = imageReader?.acquireLatestImage() ?: return
        image.use {
            val plane = it.planes[0]
            val padded = Bitmap.createBitmap(
                plane.rowStride / plane.pixelStride, it.height, Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(plane.buffer)
            val origin = IntArray(2)
            arrowView.getLocationOnScreen(origin)
            val rect = Rect(origin[0], origin[1], origin[0] + arrowView.width, origin[1] + arrowView.height)
            boardTracker.onFrame(padded, rect, arrowView.mask)
            padded.recycle()
        }
    }

    private fun statusFor(position: Position): String {
        val side = if (position.turn == PieceColor.WHITE) "White" else "Black"
        return when {
            position.legalMoves().isEmpty() -> if (position.inCheck(position.turn)) "Checkmate" else "Stalemate"
            position.inCheck(position.turn) -> "$side is in check"
            else -> "$side to move"
        }
    }

    private fun publish(position: Position?, status: String) {
        mainHandler.post {
            shownPosition = position
            statusView.text = status
            refreshArrows()
        }
    }

    private fun showStatus(text: String) {
        mainHandler.post { statusView.text = text }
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
                resetTracker()
                showStatus("Box locked")
            }
            windowManager.updateViewLayout(arrowView, boardParams)
        }

        barView.findViewById<Button>(R.id.btnFlip).setOnClickListener {
            arrowView.isBoardFlipped = !arrowView.isBoardFlipped
            // Re-read the board the other way round if a game is running
            captureHandler?.post {
                follower = null
                boardTracker.reset()
            }
        }

        startButton.setOnClickListener {
            val starting = startButton.text == "Start game"
            startButton.text = if (starting) "End game" else "Start game"
            publish(null, if (starting) "Reading the board..." else "Game ended")
            captureHandler?.post {
                if (starting) {
                    notes.clear()
                    saveNotes()
                    boardTracker.reset()
                }
                follower = null
                recording = starting
            }
        }

        barView.findViewById<Button>(R.id.btnMoves).setOnClickListener {
            val scroll = barView.findViewById<View>(R.id.scrollMoves)
            scroll.visibility = if (scroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        barView.findViewById<Button>(R.id.btnClear).setOnClickListener {
            startButton.text = "Start game"
            publish(null, "Game cleared")
            captureHandler?.post {
                recording = false
                follower = null
                notes.clear()
                saveNotes()
            }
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
        }

        pieceButtons.forEach { (type, btn) ->
            btn.setOnClickListener { selectPiece(type) }
        }
        btnAll.setOnClickListener { selectPiece(null) }
    }

    private fun refreshArrows() {
        val type = selectedType
        val position = shownPosition
        if (position == null) {
            arrowView.arrows = emptyList()
            return
        }
        arrowView.arrows = position.legalMoves(selectedColor)
            .distinctBy { it.from to it.to }
            .filter { type == null || position.board[it.from]?.type == type }
            .map {
                ArrowMove(it.from / 8, it.from % 8, it.to / 8, it.to % 8, it.capturedSquare != null)
            }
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