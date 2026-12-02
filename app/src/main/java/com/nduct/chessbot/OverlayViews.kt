package com.nduct.chessbot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class BoardArrowView(context: Context) : View(context) {
    private var startX = 0f
    private var startY = 0f
    private var endX = 0f
    private var endY = 0f
    private var hasArrow = false

    private var secStartX = 0f
    private var secStartY = 0f
    private var secEndX = 0f
    private var secEndY = 0f
    private var hasSecArrow = false

    private val winLoc = IntArray(2)

    private val primaryLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 0, 230, 118)
        strokeWidth = 14f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val primaryHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 0, 230, 118)
        style = Paint.Style.FILL
    }

    private val secondaryLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 213, 79)
        strokeWidth = 9f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val secondaryHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 255, 213, 79)
        style = Paint.Style.FILL
    }

    fun setArrows(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        sx1: Float? = null,
        sy1: Float? = null,
        sx2: Float? = null,
        sy2: Float? = null
    ) {
        startX = x1
        startY = y1
        endX = x2
        endY = y2
        hasArrow = true
        if (sx1 != null && sy1 != null && sx2 != null && sy2 != null) {
            secStartX = sx1
            secStartY = sy1
            secEndX = sx2
            secEndY = sy2
            hasSecArrow = true
        } else {
            hasSecArrow = false
        }
        invalidate()
    }

    fun clearArrow() {
        hasArrow = false
        hasSecArrow = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasArrow && !hasSecArrow) return

        getLocationOnScreen(winLoc)
        val ox = winLoc[0].toFloat()
        val oy = winLoc[1].toFloat()

        if (hasSecArrow) {
            drawArrow(
                canvas,
                secStartX - ox,
                secStartY - oy,
                secEndX - ox,
                secEndY - oy,
                secondaryLinePaint,
                secondaryHeadPaint,
                28.0
            )
        }
        if (hasArrow) {
            drawArrow(
                canvas,
                startX - ox,
                startY - oy,
                endX - ox,
                endY - oy,
                primaryLinePaint,
                primaryHeadPaint,
                36.0
            )
        }
    }

    private fun drawArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        lineP: Paint,
        headP: Paint,
        arrowLen: Double
    ) {
        canvas.drawLine(x1, y1, x2, y2, lineP)
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val arrowAngle = Math.toRadians(28.0)

        val xA = (x2 - arrowLen * cos(angle - arrowAngle)).toFloat()
        val yA = (y2 - arrowLen * sin(angle - arrowAngle)).toFloat()
        val xB = (x2 - arrowLen * cos(angle + arrowAngle)).toFloat()
        val yB = (y2 - arrowLen * sin(angle + arrowAngle)).toFloat()

        val path = Path().apply {
            moveTo(x2, y2)
            lineTo(xA, yA)
            lineTo(xB, yB)
            close()
        }
        canvas.drawPath(path, headP)
    }
}

class CalibrateBoxView(
    context: Context,
    initialScreenRect: Rect,
    private val screenW: Int,
    private val screenH: Int
) : View(context) {

    /**
     * Luôn lưu boardRect theo tọa độ màn hình tuyệt đối (raw screen coordinates).
     */
    var boardRect: Rect = Rect(initialScreenRect)
        private set

    private val winLoc = IntArray(2)

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 0, 230, 118)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 193, 7)
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        setShadowLayer(4f, 1f, 1f, Color.BLACK)
    }

    private var mode = 0 // 0=none, 1=move, 2=resize bottom-right
    private var lastRawX = 0f
    private var lastRawY = 0f

    fun setBoardRect(newRect: Rect) {
        boardRect = Rect(newRect)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        getLocationOnScreen(winLoc)
        val ox = winLoc[0]
        val oy = winLoc[1]

        canvas.drawColor(Color.argb(55, 0, 0, 0))

        val drawRect = Rect(
            boardRect.left - ox,
            boardRect.top - oy,
            boardRect.right - ox,
            boardRect.bottom - oy
        )
        canvas.drawRect(drawRect, borderPaint)

        val sqW = drawRect.width() / 8f
        val sqH = drawRect.height() / 8f
        for (i in 1 until 8) {
            val x = drawRect.left + i * sqW
            canvas.drawLine(x, drawRect.top.toFloat(), x, drawRect.bottom.toFloat(), gridPaint)
            val y = drawRect.top + i * sqH
            canvas.drawLine(drawRect.left.toFloat(), y, drawRect.right.toFloat(), y, gridPaint)
        }

        // Nút kéo phóng to/thu nhỏ ở góc dưới bên phải
        canvas.drawCircle(drawRect.right.toFloat(), drawRect.bottom.toFloat(), 28f, handlePaint)
        canvas.drawText(
            "Vùng bàn cờ: ${boardRect.left},${boardRect.top} (${boardRect.width()}px)",
            (drawRect.left + 12).toFloat(),
            maxOf(40f, (drawRect.top - 16).toFloat()),
            labelPaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rx = event.rawX
        val ry = event.rawY
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = rx
                lastRawY = ry
                val nearCorner = abs(rx - boardRect.right) < 70f && abs(ry - boardRect.bottom) < 70f
                mode = when {
                    nearCorner -> 2
                    boardRect.contains(rx.toInt(), ry.toInt()) -> 1
                    else -> 0
                }
                return mode != 0
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (rx - lastRawX).toInt()
                val dy = (ry - lastRawY).toInt()
                if (mode == 1) {
                    val w = boardRect.width()
                    val h = boardRect.height()
                    val newL = (boardRect.left + dx).coerceIn(0, maxOf(0, screenW - w))
                    val newT = (boardRect.top + dy).coerceIn(0, maxOf(0, screenH - h))
                    boardRect.set(newL, newT, newL + w, newT + h)
                    invalidate()
                } else if (mode == 2) {
                    val maxSize = minOf(screenW - boardRect.left, screenH - boardRect.top)
                    val newSize = (boardRect.width() + dx).coerceIn(240, maxOf(240, maxSize))
                    boardRect.right = boardRect.left + newSize
                    boardRect.bottom = boardRect.top + newSize
                    invalidate()
                }
                lastRawX = rx
                lastRawY = ry
                return mode != 0
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mode = 0
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
