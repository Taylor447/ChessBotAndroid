package com.nduct.chessbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class ChessAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ChessAccessibilityService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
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

    fun playMoveTap(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        isPromotion: Boolean,
        canContinue: () -> Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        tap(x1, y1, 75L, canContinue) { ok1 ->
            if (!ok1) {
                onFinished(false)
                return@tap
            }
            handler.postDelayed({
                tap(x2, y2, 75L, canContinue) { ok2 ->
                    if (isPromotion && ok2) {
                        handler.postDelayed({
                            tap(x2, y2, 75L, canContinue) { onFinished(it) }
                        }, 260L)
                    } else {
                        onFinished(ok2)
                    }
                }
            }, 140L)
        }
    }

    fun playMoveSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        isPromotion: Boolean,
        canContinue: () -> Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        swipe(x1, y1, x2, y2, 280L, canContinue) { ok ->
            if (isPromotion && ok) {
                handler.postDelayed({
                    tap(x2, y2, 75L, canContinue) { onFinished(it) }
                }, 260L)
            } else {
                onFinished(ok)
            }
        }
    }
}
