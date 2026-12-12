package com.nduct.chessbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.math.sqrt

class ChessAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ChessAccessibilityService? = null
            private set

        @Volatile
        var foregroundPackageName: String? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val sourcePackage = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (sourcePackage == packageName || sourcePackage in setOf(
                "android", "com.android.systemui", "com.android.settings", "com.google.android.inputmethod.latin"
            )
        ) {
            return
        }
        foregroundPackageName = sourcePackage
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
            foregroundPackageName = null
        }
    }

    fun tap(
        x: Float,
        y: Float,
        durationMs: Long,
        canContinue: () -> Boolean,
        onDone: (Boolean) -> Unit
    ) {
        handler.post {
            if (!canContinue()) {
                onDone(false)
                return@post
            }
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            }, handler)
            if (!dispatched) {
                onDone(false)
            }
        }
    }

    /**
     * Vuốt trong 1 StrokeDescription duy nhất để không bao giờ bị ngắt kết nối giữa chừng trên Android 11:
     * giữ nhẹ ở điểm đầu -> kéo mượt đến điểm đích -> giữ nhẹ ở điểm đích rồi nhả tay thả quân.
     */
    fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        canContinue: () -> Boolean,
        onDone: (Boolean) -> Unit
    ) {
        handler.post {
            if (!canContinue()) {
                onDone(false)
                return@post
            }
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x1 + 3f, y1)
                lineTo(x1, y1)
                lineTo(x2, y2)
                lineTo(x2 + 3f, y2)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            }, handler)
            if (!dispatched) {
                onDone(false)
            }
        }
    }

    /**
     * Tính toán vị trí nút Queen (Hậu) trong hộp thoại phong tốt.
     * Trên hầu hết các app cờ (chess.com, lichess, v.v.), hộp thoại xuất hiện gần ô đích,
     * với Queen ở vị trí trên cùng (trên ô đích một khoảng bằng 1.5-2 ô cờ).
     */
    private fun calculateQueenPromotionTap(x: Float, y: Float, squareSize: Float, isWhitePromoting: Boolean): Pair<Float, Float> {
        // Queen button usually appears above the promotion square for white, below for black
        // Offset is approximately 1.5-2 square heights
        val offset = squareSize * 1.8f
        val queenY = if (isWhitePromoting) y - offset else y + offset
        return x to queenY
    }

    fun playMoveTap(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        isPromotion: Boolean,
        humanLike: Boolean,
        canContinue: () -> Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        // For promotion, we need the square size to calculate Queen button position
        // Estimate square size from the move distance
        val squareSize = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))
        val isWhitePromoting = y2 < y1 // White promotes going up (toward rank 8)
        val tapDurationMs = if (humanLike) kotlin.random.Random.nextLong(65L, 141L) else 75L
        val tapPauseMs = if (humanLike) kotlin.random.Random.nextLong(150L, 301L) else 140L

        tap(x1, y1, tapDurationMs, canContinue) { ok1 ->
            if (!ok1) {
                onFinished(false)
                return@tap
            }
            handler.postDelayed({
                tap(x2, y2, tapDurationMs, canContinue) { ok2 ->
                    if (isPromotion && ok2) {
                        // Wait for promotion dialog to appear, then tap Queen button
                        handler.postDelayed({
                            val (queenX, queenY) = calculateQueenPromotionTap(x2, y2, squareSize, isWhitePromoting)
                            tap(queenX, queenY, tapDurationMs, canContinue) { onFinished(it) }
                        }, if (humanLike) kotlin.random.Random.nextLong(260L, 431L) else 300L)
                    } else {
                        onFinished(ok2)
                    }
                }
            }, tapPauseMs)
        }
    }

    fun playMoveSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        isPromotion: Boolean,
        humanLike: Boolean,
        canContinue: () -> Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        // For promotion, we need the square size to calculate Queen button position
        val squareSize = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))
        val isWhitePromoting = y2 < y1 // White promotes going up (toward rank 8)
        val swipeDurationMs = if (humanLike) kotlin.random.Random.nextLong(210L, 471L) else 280L

        swipe(x1, y1, x2, y2, swipeDurationMs, canContinue) { ok ->
            if (isPromotion && ok) {
                // Wait for promotion dialog to appear, then tap Queen button
                handler.postDelayed({
                    val (queenX, queenY) = calculateQueenPromotionTap(x2, y2, squareSize, isWhitePromoting)
                    val tapDurationMs = if (humanLike) kotlin.random.Random.nextLong(65L, 141L) else 75L
                    tap(queenX, queenY, tapDurationMs, canContinue) { onFinished(it) }
                }, if (humanLike) kotlin.random.Random.nextLong(260L, 431L) else 300L)
            } else {
                onFinished(ok)
            }
        }
    }
}
