package com.nduct.chessbot

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.File
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Rank
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class OverlayService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_PLAY_WHITE = "play_white"
        const val EXTRA_AUTO_PLAY = "auto_play"
        const val EXTRA_HUMAN_LIKE = "human_like"
        const val EXTRA_MOVE_MODE = "move_mode" // "swipe" hoặc "tap"
        const val EXTRA_ELO = "elo"
        const val EXTRA_MOVETIME = "movetime"
        const val ACTION_STOP = "com.nduct.chessbot.ACTION_STOP"
        private const val PREFS = "chess_bot_prefs"
        private const val CHANNEL_ID = "chess_bot_channel"
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val loopGen = AtomicInteger(0)

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 720
    private var screenH = 1600
    private var screenDensity = 320

    private lateinit var stockfish: StockfishEngine
    private lateinit var pieceClassifier: PieceClassifier
    private val tracker = BoardTracker()
    private var board = Board()

    @Volatile private var playAsWhite = true
    @Volatile private var autoPlay = true
    @Volatile private var humanLike = true
    @Volatile private var moveMode = "swipe"
    private var targetElo = 3200
    private var movetimeMs = 1000
    @Volatile
    private var isRunningBot = false
    private var isCalibrating = false
    private var hasStarted = false

    @Volatile private var boardRect = Rect(0, 580, 720, 1300)
    private var confirmedObservation: Array<BoardTracker.SquareState>? = null
    private var activeBoardPackage: String? = null
    private var pendingMove: Move? = null
    private var canRetryWithTap = false
    private var lastCapturedBitmap: Bitmap? = null
    private var screenFrame = 0L
    private var frameBeforeGesture = -1L

    private var bubbleContainer: LinearLayout? = null
    private var miniStatusText: TextView? = null
    private var panelView: View? = null
    private var arrowView: BoardArrowView? = null
    private var calibrateView: CalibrateBoxView? = null
    private var calibrateBarView: View? = null
    private var statusText: TextView? = null
    private var startStopButton: Button? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        screenDensity = metrics.densityDpi

        loadBoardRect()
        stockfish = StockfishEngine(this)
        pieceClassifier = PieceClassifier(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChessBot 3200 đang chạy")
            .setContentText("Chạm vào bong bóng nổi ♟ hoặc bấm Dừng ở đây")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt Overlay", stopPending)
            .setOngoing(true)
            .build()
        startForeground(101, notification)

        if (intent != null) {
            pauseTracking()
            playAsWhite = intent.getBooleanExtra(EXTRA_PLAY_WHITE, true)
            autoPlay = intent.getBooleanExtra(EXTRA_AUTO_PLAY, true)
            humanLike = intent.getBooleanExtra(EXTRA_HUMAN_LIKE, true)
            moveMode = intent.getStringExtra(EXTRA_MOVE_MODE) ?: "swipe"
            targetElo = intent.getIntExtra(EXTRA_ELO, 3200)
            movetimeMs = intent.getIntExtra(EXTRA_MOVETIME, 1000)

            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val resultData: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                setupMediaProjection(resultCode, resultData)
            }
        }

        if (arrowView == null) showArrowOverlay()
        if (bubbleContainer == null) showFloatingBubble()
        updateStatus("Sẵn sàng (${if (playAsWhite) "Trắng" else "Đen"})")

        return START_STICKY
    }

    @Synchronized
    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data)
        mediaProjection = projection
        lastCapturedBitmap = null
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (mediaProjection === projection) {
                    pauseTracking()
                    updateStatus("Mất quyền chụp màn hình")
                }
            }
        }, mainHandler)

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ChessBotCapture",
            screenW,
            screenH,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            null
        )
    }

    @Synchronized
    private fun clearCapturedScreen() {
        lastCapturedBitmap?.recycle()
        lastCapturedBitmap = null
    }

    @Synchronized
    private fun captureScreen(waitForNewFrameMs: Long = 0L): Bitmap? {
        var image = imageReader?.acquireLatestImage()
        if (image == null && waitForNewFrameMs > 0L) {
            val deadline = System.currentTimeMillis() + waitForNewFrameMs
            while (image == null && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(40L)
                } catch (_: InterruptedException) {
                    break
                }
                image = imageReader?.acquireLatestImage()
            }
        }
        if (image == null) return lastCapturedBitmap
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenW
            val tempBmp = Bitmap.createBitmap(
                screenW + rowPadding / pixelStride,
                screenH,
                Bitmap.Config.ARGB_8888
            )
            tempBmp.copyPixelsFromBuffer(buffer)
            val cropped = if (tempBmp.width == screenW) {
                tempBmp
            } else {
                val c = Bitmap.createBitmap(tempBmp, 0, 0, screenW, screenH)
                tempBmp.recycle()
                c
            }
            val old = lastCapturedBitmap
            lastCapturedBitmap = cropped
            screenFrame++
            if (old != null && old !== cropped && !old.isRecycled) {
                old.recycle()
            }
            cropped
        } catch (_: Exception) {
            lastCapturedBitmap
        } finally {
            image.close()
        }
    }

    private fun fullScreenOverlayParams(touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    private fun showArrowOverlay() {
        arrowView = BoardArrowView(this)
        windowManager.addView(arrowView, fullScreenOverlayParams(touchable = false))
    }

    private fun showFloatingBubble() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btn = TextView(this).apply {
            text = "♟"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(24, 14, 24, 14)
            setBackgroundColor(Color.argb(230, 33, 150, 243))
        }

        val pill = TextView(this).apply {
            text = "Sẵn sàng"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(16, 10, 18, 10)
            setBackgroundColor(Color.argb(210, 24, 28, 36))
        }

        container.addView(btn)
        container.addView(pill)
        miniStatusText = pill

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 16
            y = 220
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    windowManager.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }
        bubbleContainer = container
        windowManager.addView(container, params)
    }

    private fun updateStatus(msg: String) {
        statusText?.text = msg
        miniStatusText?.text = msg
    }

    private fun closePanel() {
        panelView?.let {
            windowManager.removeView(it)
            panelView = null
            statusText = null
            startStopButton = null
        }
    }

    private fun togglePanel() {
        if (panelView != null) {
            closePanel()
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.argb(242, 26, 30, 38))
        }

        statusText = TextView(this).apply {
            text = miniStatusText?.text ?: "Sẵn sàng"
            setTextColor(Color.rgb(0, 230, 118))
            textSize = 14f
            setPadding(0, 0, 0, 10)
        }
        layout.addView(statusText)

        val btnStartStop = Button(this).apply {
            text = startStopLabel()
            setOnClickListener {
                if (isRunningBot) {
                    pauseTracking()
                    updateStatus("Đã tạm dừng")
                } else {
                    closePanel()
                    startTracking(continuous = true)
                }
            }
        }
        startStopButton = btnStartStop
        layout.addView(btnStartStop)

        val btnMoveNow = Button(this).apply {
            text = "⚡ Đi 1 nước ngay"
            setOnClickListener {
                closePanel()
                startTracking(continuous = false)
            }
        }
        layout.addView(btnMoveNow)

        val btnSyncFen = Button(this).apply {
            text = "🔍 Quét FEN (khi đến lượt bạn)"
            setOnClickListener { scanFen() }
        }
        layout.addView(btnSyncFen)

        val btnLearn = Button(this).apply {
            text = "🎓 Học quân cờ (App khác)"
            setOnClickListener {
                val targetPackage = ChessAccessibilityService.foregroundPackageName
                closePanel()
                pauseTracking()
                worker.execute {
                    pieceClassifier.useProfile(targetPackage)
                    val bmp = captureScreen(waitForNewFrameMs = 150L)
                    val ok = bmp != null && pieceClassifier.learnFromStartingBoard(
                        bmp, boardRect, playAsWhite, targetPackage
                    )
                    mainHandler.post {
                        Toast.makeText(
                            this@OverlayService,
                            if (ok) "Đã lưu mẫu quân cho ứng dụng này. Mẫu sẽ dùng lại ở lần sau."
                            else "Không học được. Hãy căn đúng bàn cờ đầu ván rồi thử lại.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
        layout.addView(btnLearn)
        layout.addView(TextView(this).apply {
            text = "App cờ mới: căn bàn cờ, mở ván mới rồi học quân một lần. Mẫu được lưu riêng theo app."
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(4, 0, 4, 12)
        })

        val btnSide = Button(this).apply {
            text = "🔁 Phe: ${if (playAsWhite) "Trắng" else "Đen"}"
            setOnClickListener {
                pauseTracking()
                playAsWhite = !playAsWhite
                text = "🔁 Phe: ${if (playAsWhite) "Trắng" else "Đen"}"
                worker.execute {
                    if (confirmedObservation != null) confirmedObservation = tracker.boardToSquareStates(board)
                }
                updateStatus("Đổi sang: ${if (playAsWhite) "Trắng" else "Đen"}")
            }
        }
        layout.addView(btnSide)

        val btnMode = Button(this).apply {
            fun label() = when {
                !autoPlay -> "🎯 Chế độ: Chỉ gợi ý (Top 2)"
                moveMode == "swipe" -> "👆 Chế độ: Tự kéo (Swipe)"
                else -> "👆 Chế độ: Tự chạm (Tap)"
            }
            text = label()
            setOnClickListener {
                pauseTracking()
                if (autoPlay && moveMode == "swipe") {
                    moveMode = "tap"
                } else if (autoPlay && moveMode == "tap") {
                    autoPlay = false
                } else {
                    autoPlay = true
                    moveMode = "swipe"
                }
                text = label()
                if (hasStarted) updateStatus("Đã đổi chế độ • Bấm Tiếp tục")
            }
        }
        layout.addView(btnMode)

        val btnCalibrate = Button(this).apply {
            text = "📐 Căn khung bàn cờ"
            setOnClickListener {
                closePanel()
                openCalibrateMode()
            }
        }
        layout.addView(btnCalibrate)

        val btnUndo = Button(this).apply {
            text = "↩ Lùi 1 nước (Undo)"
            setOnClickListener {
                pauseTracking()
                val generation = loopGen.get()
                worker.execute {
                    val canUndo = board.backup.isNotEmpty()
                    if (canUndo) {
                        board.undoMove()
                        confirmedObservation = tracker.boardToSquareStates(board)
                        pendingMove = null
                    }
                    mainHandler.post {
                        if (loopGen.get() != generation) return@post
                        if (canUndo) updateStatus("Đã lùi 1 nước")
                        else Toast.makeText(this@OverlayService, "Chưa có nước nào để lùi", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        layout.addView(btnUndo)

        val btnReset = Button(this).apply {
            text = "🔄 Ván mới (Reset)"
            setOnClickListener {
                pauseTracking()
                hasStarted = false
                worker.execute {
                    board = Board()
                    confirmedObservation = null
                    pendingMove = null
                }
                closePanel()
                updateStatus("Đã reset ván mới")
            }
        }
        layout.addView(btnReset)

        val btnClose = Button(this).apply {
            text = "❌ Tắt Overlay"
            setOnClickListener { stopSelf() }
        }
        layout.addView(btnClose)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 120
            y = 220
        }
        panelView = layout
        windowManager.addView(layout, params)
    }

    private fun openCalibrateMode() {
        if (isCalibrating) return
        isCalibrating = true
        pauseTracking()
        activateCurrentBoardProfile()

        val cView = CalibrateBoxView(this, boardRect, screenW, screenH)
        calibrateView = cView
        windowManager.addView(cView, fullScreenOverlayParams(touchable = true))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 12, 16, 12)
            setBackgroundColor(Color.argb(240, 22, 26, 34))
        }

        val btnAuto = Button(this).apply {
            text = "🔍 Tự dò"
            setOnClickListener {
                worker.execute {
                    val bmp = captureScreen()
                    val detected = bmp?.let { tracker.autoDetectBoardRect(it) }
                    mainHandler.post {
                        if (detected != null) {
                            cView.setBoardRect(detected)
                            Toast.makeText(this@OverlayService, "Đã dò thấy bàn cờ!", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@OverlayService, "Không tự dò được, hãy kéo tay!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        bar.addView(btnAuto)

        val btnSave = Button(this).apply {
            text = "💾 Lưu khung"
            setOnClickListener {
                boardRect = Rect(cView.boardRect)
                worker.execute {
                    if (confirmedObservation != null) confirmedObservation = tracker.boardToSquareStates(board)
                }
                saveBoardRect()
                closeCalibrateMode()
                Toast.makeText(this@OverlayService, "Đã lưu bàn cờ (${boardRect.left},${boardRect.top})", Toast.LENGTH_SHORT).show()
            }
        }
        bar.addView(btnSave)

        val btnCancel = Button(this).apply {
            text = "✖ Hủy"
            setOnClickListener { closeCalibrateMode() }
        }
        bar.addView(btnCancel)

        val barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 80
        }
        calibrateBarView = bar
        windowManager.addView(bar, barParams)
    }

    private fun closeCalibrateMode() {
        isCalibrating = false
        calibrateBarView?.let {
            windowManager.removeView(it)
            calibrateBarView = null
        }
        calibrateView?.let {
            windowManager.removeView(it)
            calibrateView = null
        }
    }

    private data class AlignedFen(val rect: Rect, val recognition: PieceClassifier.FenRecognition)

    private fun scanFen() {
        closePanel()
        pauseTracking()
        val generation = loopGen.get()
        val bubble = bubbleContainer
        bubble?.visibility = View.INVISIBLE

        mainHandler.postDelayed({
            if (loopGen.get() != generation) {
                bubble?.visibility = View.VISIBLE
                return@postDelayed
            }
            worker.execute {
                val result = runCatching {
                    if (loopGen.get() != generation) return@runCatching null
                    activateCurrentBoardProfile()
                    val frame = captureScreen(waitForNewFrameMs = 350L)
                        ?: error("Không nhận được ảnh màn hình. Hãy cấp lại quyền chụp màn hình.")
                    val scan = findAlignedFen(frame, playAsWhite, turnSide = null)
                        ?: error("Chưa đọc rõ thế cờ. Hãy lưu khung sát 8×8 ô rồi quét lại khi quân cờ đứng yên.")
                    val imported = Board().apply { loadFromFen(scan.recognition.fen) }
                    val recovered = tracker.recoverPosition(board, imported)
                        ?: tracker.recoverPosition(Board(), imported)
                        ?: imported
                    val side = recovered.sideToMove
                    if (recovered.squareAttackedBy(recovered.getKingSquare(side.flip()), side) != 0L) {
                        error("Thế cờ và lượt đi không khớp. Kiểm tra phe ở dưới và quét khi đến lượt bạn.")
                    }
                    val whiteAtBottom = scan.recognition.whiteAtBottom
                    val observation = observeBoard(frame, scan.rect, whiteAtBottom)
                    if (loopGen.get() != generation) return@runCatching null
                    useBoardRect(scan.rect)
                    playAsWhite = whiteAtBottom
                    board = recovered
                    confirmedObservation = observation
                    pendingMove = null
                    canRetryWithTap = false
                    val sideName = if (side == Side.WHITE) "Trắng" else "Đen"
                    "Đã quét FEN · $sideName đi"
                }
                mainHandler.post {
                    bubble?.visibility = View.VISIBLE
                    if (loopGen.get() != generation) return@post
                    result.onSuccess { it?.let(::updateStatus) }.onFailure {
                        val message = it.message ?: "Không đọc được thế cờ. Hãy thử quét lại."
                        updateStatus("Quét FEN thất bại")
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, 160L)
    }

    private fun useBoardRect(rect: Rect) {
        if (rect != boardRect) {
            boardRect = rect
            saveBoardRect()
        }
    }

    private fun findAlignedFen(
        bitmap: Bitmap,
        whiteAtBottom: Boolean,
        turnSide: Side?
    ): AlignedFen? {
        activateCurrentBoardProfile()
        val saved = boardRect
        var best = pieceClassifier.recognizeFenWithScore(bitmap, saved, whiteAtBottom, turnSide)
            ?.let { AlignedFen(saved, it) }
        if (best != null && best.recognition.confidence >= 0.85f) return best

        val candidates = linkedSetOf<Rect>()
        val detected = tracker.autoDetectBoardRect(bitmap)
        for (base in listOfNotNull(detected, saved)) {
            if (base.height() > bitmap.height || base.width() > bitmap.width) continue
            for (dy in listOf(0, 4, -4, 8, -8, 12, -12, 16, -16)) {
                val top = (base.top + dy).coerceIn(0, bitmap.height - base.height())
                candidates.add(Rect(base.left, top, base.right, top + base.height()))
            }
        }
        for (rect in candidates) {
            if (rect == saved) continue
            val recognition = pieceClassifier.recognizeFenWithScore(bitmap, rect, whiteAtBottom, turnSide) ?: continue
            if (best == null || recognition.confidence > best.recognition.confidence) {
                best = AlignedFen(rect, recognition)
            }
        }
        return best?.takeIf { it.recognition.confidence >= 0.72f }
    }

    private fun isActive(generation: Int): Boolean = isRunningBot && loopGen.get() == generation

    private fun startStopLabel(): String = when {
        isRunningBot -> "⏸ Dừng Bot"
        hasStarted -> "▶ Tiếp tục"
        else -> "▶ Bắt đầu chơi"
    }

    private fun pauseTracking() {
        isRunningBot = false
        loopGen.incrementAndGet()
        startStopButton?.text = startStopLabel()
        arrowView?.clearArrow()
    }

    private fun postTrackingStatus(generation: Int, message: String) {
        mainHandler.post {
            if (isActive(generation) && miniStatusText?.text != message) updateStatus(message)
        }
    }

    private fun startTracking(continuous: Boolean) {
        if (isRunningBot) return
        val generation = loopGen.incrementAndGet()
        hasStarted = true
        isRunningBot = true
        arrowView?.clearArrow()
        updateStatus("Đang đối chiếu thế cờ...")
        worker.execute {
            val message = try {
                trackGame(generation, continuous)
            } catch (e: Exception) {
                "Lỗi: ${e.message}"
            }
            mainHandler.post {
                if (isActive(generation)) {
                    isRunningBot = false
                    startStopButton?.text = startStopLabel()
                    message?.let(::updateStatus)
                }
            }
        }
    }

    private fun trackGame(generation: Int, continuous: Boolean): String? {
        val mySide = if (playAsWhite) Side.WHITE else Side.BLACK
        var allowReply = true
        var mismatchSince = SystemClock.elapsedRealtime()
        var engineStarted = false

        while (isActive(generation)) {
            if (pendingMove != null) {
                val originalFen = board.fen
                val failure = settlePendingMove(generation, continuous, resuming = true)
                if (!isActive(generation) || failure != null) return failure
                if (!continuous && board.fen != originalFen) return "Đã xác nhận nước đi"
            }

            if (!synchronizeBoard(generation, allowReply)) {
                val elapsed = SystemClock.elapsedRealtime() - mismatchSince
                if (elapsed >= 3000L) {
                    val currentPackage = activeBoardPackage
                    val message = if (currentPackage != null && !pieceClassifier.hasProfile(currentPackage)) {
                        "Chưa có mẫu quân cho app này • Học quân ở đầu ván"
                    } else {
                        "Chưa khớp thế cờ • Quét FEN khi đến lượt bạn"
                    }
                    if (!continuous) return message
                    postTrackingStatus(generation, message)
                } else {
                    postTrackingStatus(generation, "Đang đối chiếu thế cờ...")
                }
                Thread.sleep(160L)
                continue
            }

            if (!isActive(generation)) return null
            allowReply = false
            mismatchSince = SystemClock.elapsedRealtime()
            if (board.isMated) return "Chiếu hết!"
            if (board.isDraw) return "Hòa cờ!"
            if (board.sideToMove != mySide) {
                if (!continuous) return "Chờ đối thủ..."
                postTrackingStatus(generation, "Chờ đối thủ...")
                Thread.sleep(160L)
                continue
            }

            postTrackingStatus(generation, "Đang tính...")
            val pvCount = if (autoPlay && !humanLike) 1 else 2
            if (!engineStarted) {
                stockfish.start(elo = targetElo, multiPv = pvCount)
                engineStarted = true
            }
            val fen = board.fen
            val searchTimeMs = if (autoPlay && humanLike) humanSearchTimeMs() else movetimeMs
            val result = stockfish.getBestMove(fen, searchTimeMs, multiPv = pvCount)
            if (!isActive(generation)) return null

            if (autoPlay && humanLike) {
                postTrackingStatus(generation, "Đang cân nhắc...")
                Thread.sleep(humanThinkingPauseMs())
                if (!isActive(generation)) return null
            }

            // The screen may have changed during the engine search.
            if (!synchronizeBoard(generation, allowReply = true) || board.fen != fen) continue
            val move = chooseMove(result) ?: return "Hết nước đi"
            val failure = performMoveOnBoard(generation, move, result, continuous)
            if (failure != null || !isActive(generation)) return failure
            if (!continuous) return if (autoPlay) "Đã xác nhận nước đi" else null
        }
        return null
    }

    private fun humanSearchTimeMs(): Int =
        (movetimeMs * kotlin.random.Random.nextDouble(0.75, 1.35)).toInt().coerceIn(200, 5000)

    private fun humanThinkingPauseMs(): Long {
        val legalMoves = board.legalMoves()
        val captures = legalMoves.count { board.getPiece(it.to) != Piece.NONE }
        val basePause = kotlin.random.Random.nextLong(350L, 1301L)
        val mobilityFactor = 0.7f + legalMoves.size.coerceAtMost(45) / 45f * 0.75f
        val tacticalPause = when {
            captures >= 4 -> 420L
            captures > 0 -> 180L
            else -> 0L
        }
        return ((basePause + tacticalPause) * mobilityFactor).toLong().coerceIn(300L, 2400L)
    }

    private fun chooseMove(result: StockfishEngine.EngineResult): Move? {
        val best = result.bestMove?.let { parseUciMove(it, board) } ?: return null
        if (!autoPlay || !humanLike) return best

        val second = result.secondMove?.let { parseUciMove(it, board) } ?: return best
        val scoreGap = result.scoreGapCp ?: return best
        val (maxGapCp, selectionChance) = when {
            targetElo < 1600 -> 180 to 0.32
            targetElo < 2200 -> 100 to 0.20
            else -> 50 to 0.08
        }
        return if (scoreGap <= maxGapCp && kotlin.random.Random.nextDouble() < selectionChance) second else best
    }

    private fun observeBoard(
        bitmap: Bitmap,
        rect: Rect = boardRect,
        whiteAtBottom: Boolean = playAsWhite
    ): Array<BoardTracker.SquareState> = tracker.analyzeBoardState(bitmap, rect, whiteAtBottom)

    /**
     * Kiểm tra xem có tốt nào sắp phong không (tốt trắng ở hàng 7, tốt đen ở hàng 2).
     * Trả về danh sách các ô (Square) có tốt sắp phong.
     */
    private fun getImminentPromotionSquares(): List<Square> {
        val mySide = if (playAsWhite) Side.WHITE else Side.BLACK
        val promoRank = if (mySide == Side.WHITE) 6 else 1 // 0-indexed: rank 7 = index 6, rank 2 = index 1
        val promoFile = if (mySide == Side.WHITE) 'P' else 'p'
        val squares = mutableListOf<Square>()
        val boardFen = board.fen.substringBefore(' ')
        val ranks = boardFen.split('/')
        if (ranks.size == 8) {
            val rankStr = ranks[7 - promoRank] // FEN ranks from 8 to 1
            for (file in 0 until 8) {
                val c = rankStr[file]
                if (c == promoFile) {
                    squares.add(Square.encode(Rank.values()[promoRank], File.values()[file]))
                }
            }
        }
        return squares
    }

    /**
     * Sử dụng nhận diện FEN chi tiết từ PieceClassifier để xác định trực quan các ô phong tốt.
     * Hữu ích để xác nhận khi tốt đã thực sự đến hàng cuối và sắp phong.
     */
    private fun getVisualPromotionSquares(bitmap: Bitmap): List<Square> {
        val detailed = pieceClassifier.recognizeFenDetailed(bitmap, boardRect, playAsWhite, board.sideToMove)
        return detailed?.potentialPromotionSquares?.map { idx ->
            val rank = idx / 8
            val file = idx % 8
            Square.encode(Rank.values()[rank], File.values()[file])
        } ?: emptyList()
    }

    private fun stableObservation(
        generation: Int,
        observed: Array<BoardTracker.SquareState>,
        rect: Rect = boardRect
    ): Bitmap? {
        // A static display may only deliver a new frame when something changes.
        // Poll the latest frame after the quiet interval, using the cached image if the display is idle.
        Thread.sleep(260L)
        if (!isActive(generation)) return null
        val latest = captureScreen(waitForNewFrameMs = 80L) ?: return null
        return latest.takeIf { observeBoard(it, rect).contentEquals(observed) }
    }

    private fun synchronizeBoard(generation: Int, allowReply: Boolean): Boolean {
        if (!isActive(generation)) return false
        activateCurrentBoardProfile()
        val bitmap = captureScreen(waitForNewFrameMs = 80L) ?: return false
        val observed = observeBoard(bitmap)
        val previous = confirmedObservation ?: tracker.boardToSquareStates(board)
        val pending = pendingMove
        fun readPromotionPosition(frame: Bitmap): Board? {
            val fen = pieceClassifier.recognizeFen(frame, boardRect, playAsWhite, board.sideToMove)
            return fen?.let { Board().apply { loadFromFen(it) } }
        }
        val promotionPosition by lazy { readPromotionPosition(bitmap) }
        val moves = tracker.inferScreenMoves(
            board, observed, previous, pending, allowReply = allowReply || pending != null,
            confirmPromotion = { it.promotion == Piece.NONE || promotionPosition?.getPiece(it.to) == it.promotion }
        )

        if (moves != null) {
            if (moves.isEmpty() && confirmedObservation != null) return true
            val stable = stableObservation(generation, observed) ?: return false
            if (moves.any { it.promotion != Piece.NONE }) {
                val actual = readPromotionPosition(stable) ?: return false
                if (moves.any { it.promotion != Piece.NONE && actual.getPiece(it.to) != it.promotion }) {
                    return false
                }
            }
            if (!isActive(generation)) return false
            moves.forEach { board.doMove(it) }
            confirmedObservation = observed
            if (moves.isNotEmpty()) {
                pendingMove = null
                mainHandler.post { if (isActive(generation)) arrowView?.clearArrow() }
            }
            return true
        }

        // For an already tracked game, keep the move history and turn when recognition is ambiguous.
        if (confirmedObservation != null || pending != null) return false
        val side = if (playAsWhite) Side.WHITE else Side.BLACK
        val scan = findAlignedFen(bitmap, playAsWhite, side) ?: return false
        val recognized = scan.recognition
        val aligned = observeBoard(bitmap, scan.rect)
        val startingPosition = tracker.boardToSquareStates(board)
        val candidate = Board().apply { loadFromFen(recognized.fen) }
        val candidateStates = tracker.boardToSquareStates(candidate)
        if (tracker.countMatchingSquares(candidateStates, aligned) < 60) return false

        val openingMoves = tracker.inferScreenMoves(
            board, candidateStates, startingPosition, allowReply = true
        )?.takeIf { sequence ->
            val opening = board.clone()
            sequence.forEach { opening.doMove(it) }
            opening.fen.substringBefore(' ') == candidate.fen.substringBefore(' ')
        }
        if (openingMoves == null && tracker.countMatchingSquares(startingPosition, aligned) >= 60) return false

        val stable = stableObservation(generation, aligned, scan.rect) ?: return false
        val second = pieceClassifier.recognizeFenWithScore(stable, scan.rect, playAsWhite, side)
        if (second?.fen != recognized.fen || !isActive(generation)) return false
        useBoardRect(scan.rect)
        if (openingMoves == null) board = candidate
        else openingMoves.forEach { board.doMove(it) }
        confirmedObservation = aligned
        return true
    }

    private fun activateCurrentBoardProfile(): String? {
        val packageName = ChessAccessibilityService.foregroundPackageName ?: activeBoardPackage
        if (packageName == null || packageName == activeBoardPackage) return activeBoardPackage

        val previousPackage = activeBoardPackage
        val hadPosition = confirmedObservation != null || board.backup.isNotEmpty() || pendingMove != null
        activeBoardPackage = packageName
        pieceClassifier.useProfile(packageName)
        loadBoardRect(packageName, resetWhenMissing = previousPackage != null)
        if (hadPosition) {
            board = Board()
            confirmedObservation = null
            pendingMove = null
            canRetryWithTap = false
        }
        return packageName
    }

    private fun performMoveOnBoard(
        generation: Int,
        move: Move,
        result: StockfishEngine.EngineResult,
        continuous: Boolean
    ): String? {
        val (x1, y1) = tracker.squareToCenterPx(move.from, boardRect, playAsWhite)
        val (x2, y2) = tracker.squareToCenterPx(move.to, boardRect, playAsWhite)
        if (!autoPlay) {
            val second = result.secondMove?.let { parseUciMove(it, board) }
            val secondFrom = second?.let { tracker.squareToCenterPx(it.from, boardRect, playAsWhite) }
            val secondTo = second?.let { tracker.squareToCenterPx(it.to, boardRect, playAsWhite) }
            fun showSuggestion() {
                mainHandler.post {
                    if (!isActive(generation)) return@post
                    val eval = result.evalText.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
                    val depth = if (result.depth > 0) " d${result.depth}" else ""
                    updateStatus("${result.bestMove}$eval$depth")
                    arrowView?.setArrows(
                        x1, y1, x2, y2,
                        secondFrom?.first, secondFrom?.second, secondTo?.first, secondTo?.second
                    )
                }
            }

            showSuggestion()
            val originalFen = board.fen
            while (continuous && isActive(generation) && board.fen == originalFen) {
                Thread.sleep(1000L)
                if (!isActive(generation)) break
                // A guide arrow crosses empty squares. Read the board with the arrow hidden.
                val arrowHidden = CountDownLatch(1)
                mainHandler.post {
                    if (isActive(generation)) arrowView?.clearArrow()
                    mainHandler.postDelayed({ arrowHidden.countDown() }, 80L)
                }
                if (arrowHidden.await(350L, TimeUnit.MILLISECONDS) &&
                    synchronizeBoard(generation, allowReply = true) && board.fen != originalFen
                ) break
                showSuggestion()
            }
            return null
        }

        val acc = ChessAccessibilityService.instance ?: return "Chưa bật Trợ năng!"
        if (!canSendMove(generation, move)) return "Bàn cờ đã đổi • Kiểm tra rồi bấm Tiếp tục"
        pendingMove = move
        canRetryWithTap = moveMode == "swipe"
        postTrackingStatus(generation, "Đang đi $move...")
        dispatchGestureSync(generation, acc, moveMode, move)
        return settlePendingMove(generation, continuous)
    }

    private fun canSendMove(generation: Int, move: Move): Boolean {
        if (!isActive(generation)) return false
        val bitmap = captureScreen(waitForNewFrameMs = 80L) ?: return false
        val observed = observeBoard(bitmap)
        val before = tracker.boardToSquareStates(board)
        val after = board.clone()
        if (!after.doMove(move)) return false
        val expectedAfter = tracker.boardToSquareStates(after)

        // Require every square involved in the gesture to agree with the pre-move position.
        return before.indices.all { before[it] == expectedAfter[it] || observed[it] == before[it] } &&
            tracker.matchesScreenPosition(before, observed, before, confirmedObservation ?: before)
    }

    private fun settlePendingMove(
        generation: Int,
        continuous: Boolean,
        resuming: Boolean = false
    ): String? {
        val move = pendingMove ?: return null
        postTrackingStatus(generation, "Đang xác nhận $move...")
        var deadline = SystemClock.elapsedRealtime() + 2400L
        var unchangedSince: Long? = null

        while (isActive(generation)) {
            val aligned = synchronizeBoard(generation, allowReply = true)
            if (pendingMove == null || !isActive(generation)) return null

            val now = SystemClock.elapsedRealtime()
            unchangedSince = if (aligned && screenFrame > frameBeforeGesture) unchangedSince ?: now else null
            if (now >= deadline) {
                if (unchangedSince?.let { now - it >= 500L } == true && canSendMove(generation, move)) {
                    if (resuming) {
                        pendingMove = null
                        return null
                    }
                    val acc = ChessAccessibilityService.instance
                    if (canRetryWithTap && autoPlay && acc != null) {
                        canRetryWithTap = false
                        postTrackingStatus(generation, "Đang thử chạm $move...")
                        dispatchGestureSync(generation, acc, "tap", move)
                        deadline = SystemClock.elapsedRealtime() + 2400L
                        unchangedSince = null
                        continue
                    }
                    pendingMove = null
                    return "Chưa đi được $move • Kiểm tra rồi bấm Tiếp tục"
                }
                if (!continuous) return "Chưa xác nhận được $move • Bấm Tiếp tục để kiểm tra"
                postTrackingStatus(generation, "Đang chờ bàn cờ cập nhật: $move")
            }
            Thread.sleep(100L)
        }
        return null
    }

    private fun dispatchGestureSync(
        generation: Int,
        acc: ChessAccessibilityService,
        mode: String,
        move: Move
    ) {
        val (x1, y1) = tracker.squareToCenterPx(move.from, boardRect, playAsWhite)
        val (x2, y2) = tracker.squareToCenterPx(move.to, boardRect, playAsWhite)
        val latch = CountDownLatch(1)
        val isPromo = move.promotion != Piece.NONE
        frameBeforeGesture = screenFrame
        val dispatchOpen = AtomicBoolean(true)
        val canContinue = { dispatchOpen.get() && isActive(generation) }
        if (mode == "swipe") {
            acc.playMoveSwipe(x1, y1, x2, y2, isPromo, humanLike, canContinue) { latch.countDown() }
        } else {
            acc.playMoveTap(x1, y1, x2, y2, isPromo, humanLike, canContinue) { latch.countDown() }
        }
        latch.await(2200L, TimeUnit.MILLISECONDS)
        dispatchOpen.set(false)
    }

    private fun parseUciMove(uci: String, board: Board): Move? {
        if (uci.length < 4) return null
        val from = Square.valueOf(uci.substring(0, 2).uppercase())
        val to = Square.valueOf(uci.substring(2, 4).uppercase())
        for (m in board.legalMoves()) {
            if (m.from == from && m.to == to) {
                if (uci.length == 5) {
                    val pChar = uci[4].lowercaseChar()
                    val promoName = m.promotion.name.lowercase()
                    if ((pChar == 'q' && promoName.contains("queen")) ||
                        (pChar == 'r' && promoName.contains("rook")) ||
                        (pChar == 'b' && promoName.contains("bishop")) ||
                        (pChar == 'n' && promoName.contains("knight"))
                    ) {
                        return m
                    }
                } else {
                    return m
                }
            }
        }
        return null
    }

    private fun saveBoardRect() {
        val prefix = activeBoardPackage?.let { "board_${it}_" } ?: ""
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("${prefix}left", boardRect.left)
            .putInt("${prefix}top", boardRect.top)
            .putInt("${prefix}right", boardRect.right)
            .putInt("${prefix}bottom", boardRect.bottom)
            .apply()
    }

    private fun loadBoardRect(profilePackage: String? = null, resetWhenMissing: Boolean = false) {
        val sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = profilePackage?.let { "board_${it}_" } ?: ""
        if (sp.contains("${prefix}left")) {
            boardRect = Rect(
                sp.getInt("${prefix}left", 0),
                sp.getInt("${prefix}top", 580),
                sp.getInt("${prefix}right", screenW),
                sp.getInt("${prefix}bottom", 580 + screenW)
            )
        } else if (resetWhenMissing || profilePackage == null) {
            boardRect = Rect(0, 580, screenW, 580 + screenW)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "ChessBot 3200",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pauseTracking()
        val projection = mediaProjection
        mediaProjection = null
        worker.execute {
            stockfish.stop()
            virtualDisplay?.release()
            imageReader?.close()
            projection?.stop()
            clearCapturedScreen()
        }
        worker.shutdown()
        closeCalibrateMode()
        bubbleContainer?.let { windowManager.removeView(it) }
        panelView?.let { windowManager.removeView(it) }
        arrowView?.let { windowManager.removeView(it) }
    }
}
