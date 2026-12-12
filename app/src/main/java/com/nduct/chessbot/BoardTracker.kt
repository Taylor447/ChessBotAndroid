package com.nduct.chessbot

import android.graphics.Bitmap
import android.graphics.Rect
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.File
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlin.math.abs
import kotlin.math.sqrt

class BoardTracker {

    enum class SquareState {
        EMPTY,
        WHITE_PIECE,
        BLACK_PIECE
    }

    /**
     * Trích xuất mảng ARGB vùng bàn cờ và tính đặc trưng 64 ô.
     */
    fun extractFeatures(bitmap: Bitmap, boardRect: Rect): Array<IntArray> {
        val (pixels, w, h) = extractBoardPixels(bitmap, boardRect)
        return extractFeaturesFromPixels(pixels, w, h)
    }

    fun extractBoardPixels(bitmap: Bitmap, boardRect: Rect): Triple<IntArray, Int, Int> {
        val left = boardRect.left.coerceIn(0, bitmap.width - 1)
        val top = boardRect.top.coerceIn(0, bitmap.height - 1)
        val right = boardRect.right.coerceIn(left + 8, bitmap.width)
        val bottom = boardRect.bottom.coerceIn(top + 8, bitmap.height)
        val w = right - left
        val h = bottom - top
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)
        return Triple(pixels, w, h)
    }

    /**
     * Phân tích toàn bộ 64 ô trên bàn cờ hiện tại thành EMPTY / WHITE_PIECE / BLACK_PIECE
     * dựa trên độ lệch chuẩn nội bộ (stdDev) và phân cụm độ sáng quân cờ (top 20% pixel).
     */
    fun analyzeBoardState(bitmap: Bitmap, boardRect: Rect, playAsWhite: Boolean): Array<SquareState> {
        val (pixels, w, h) = extractBoardPixels(bitmap, boardRect)
        return analyzeBoardStateFromPixels(pixels, w, h, playAsWhite)
    }

    fun analyzeBoardStateFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        playAsWhite: Boolean
    ): Array<SquareState> {
        val sqW = width / 8f
        val sqH = height / 8f
        val marginX = (sqW * 0.16f).toInt()
        val marginY = (sqH * 0.16f).toInt()
        val step = maxOf(2, (sqW / 12f).toInt())

        val stds = FloatArray(64)
        val p90s = FloatArray(64)

        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val x1 = ((col * sqW).toInt() + marginX).coerceIn(0, width - 1)
                val y1 = ((row * sqH).toInt() + marginY).coerceIn(0, height - 1)
                val x2 = (((col + 1) * sqW).toInt() - marginX).coerceIn(x1 + 1, width)
                val y2 = (((row + 1) * sqH).toInt() - marginY).coerceIn(y1 + 1, height)

                val lums = ArrayList<Int>()
                var sum = 0.0
                var y = y1
                while (y < y2) {
                    val rowOff = y * width
                    var x = x1
                    while (x < x2) {
                        val px = pixels[rowOff + x]
                        val lum = (((px shr 16) and 0xFF) + ((px shr 8) and 0xFF) + (px and 0xFF)) / 3
                        lums.add(lum)
                        sum += lum
                        x += step
                    }
                    y += step
                }

                val n = lums.size
                val idx = row * 8 + col
                if (n == 0) {
                    stds[idx] = 0f
                    p90s[idx] = 0f
                    continue
                }
                val mean = sum / n
                var varSum = 0.0
                for (v in lums) {
                    val d = v - mean
                    varSum += d * d
                }
                stds[idx] = sqrt(varSum / n).toFloat()
                lums.sort()
                val p90Idx = ((n - 1) * 0.90f).toInt().coerceIn(0, n - 1)
                p90s[idx] = lums[p90Idx].toFloat()
            }
        }

        // Tìm ngưỡng phân biệt Trắng vs Đen từ tập các ô chắc chắn có quân (std >= 7.5f)
        val occupiedP90s = ArrayList<Float>()
        for (i in 0 until 64) {
            if (stds[i] >= 7.5f) {
                occupiedP90s.add(p90s[i])
            }
        }
        val colorSplit = if (occupiedP90s.size >= 2) {
            val minP = occupiedP90s.minOrNull() ?: 100f
            val maxP = occupiedP90s.maxOrNull() ?: 200f
            if (maxP - minP > 30f) (minP + maxP) / 2f else 155f
        } else {
            155f
        }

        // Trả về mảng theo thứ tự chess.Square (0 = A1 .. 63 = H8)
        val states = Array(64) { SquareState.EMPTY }
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val gIdx = row * 8 + col
                val sq = gridToSquare(row, col, playAsWhite)
                val sqIdx = sq.ordinal
                states[sqIdx] = when {
                    stds[gIdx] < 7.5f -> SquareState.EMPTY
                    p90s[gIdx] >= colorSplit -> SquareState.WHITE_PIECE
                    else -> SquareState.BLACK_PIECE
                }
            }
        }
        return states
    }

    /**
     * Chuyển đổi Board hiện tại của chesslib sang mảng 64 SquareState để đối chiếu trực tiếp với màn hình.
     */
    fun boardToSquareStates(board: Board): Array<SquareState> {
        val states = Array(64) { SquareState.EMPTY }
        for (sq in Square.values()) {
            if (sq == Square.NONE) continue
            val p = board.getPiece(sq)
            states[sq.ordinal] = when {
                p == Piece.NONE -> SquareState.EMPTY
                p.pieceSide == Side.WHITE -> SquareState.WHITE_PIECE
                else -> SquareState.BLACK_PIECE
            }
        }
        return states
    }

    /**
     * Đếm số ô khớp giữa trạng thái Board nội bộ và ảnh chụp màn hình.
     */
    fun countMatchingSquares(expected: Array<SquareState>, observed: Array<SquareState>): Int {
        var match = 0
        for (i in 0 until 64) {
            if (expected[i] == observed[i]) match++
        }
        return match
    }

    fun matchesScreenPosition(
        expected: Array<SquareState>,
        observed: Array<SquareState>,
        previousPosition: Array<SquareState> = expected,
        previousObservation: Array<SquareState> = previousPosition
    ): Boolean = expected.indices.all { index ->
        observed[index] == expected[index] ||
            (expected[index] == previousPosition[index] && observed[index] == previousObservation[index])
    }

    fun inferScreenMoves(
        board: Board,
        observed: Array<SquareState>,
        previousObservation: Array<SquareState>,
        pendingMove: Move? = null,
        allowReply: Boolean = false,
        confirmPromotion: (Move) -> Boolean = { it.promotion == Piece.NONE }
    ): List<Move>? {
        val before = boardToSquareStates(board)
        if (matchesScreenPosition(before, observed, before, previousObservation)) return emptyList()

        fun matches(position: Board): Boolean {
            return matchesScreenPosition(boardToSquareStates(position), observed, before, previousObservation)
        }

        var oneMove: Move? = null
        val positionsAfterFirstMove = mutableListOf<Pair<Move, Board>>()
        val firstMoves = pendingMove?.let(::listOf) ?: board.legalMoves()
        for (move in firstMoves) {
            // Neither side can put one of the first mover's pieces back on its source in the reply.
            if (observed[move.from.ordinal] == before[move.from.ordinal]) continue
            val after = board.clone()
            if (!after.doMove(move)) continue
            if (matches(after) && confirmPromotion(move)) {
                if (oneMove != null) return null
                oneMove = move
            }
            if (allowReply) positionsAfterFirstMove.add(move to after)
        }
        oneMove?.let { return listOf(it) }

        var twoMoves: List<Move>? = null
        for ((first, afterFirst) in positionsAfterFirstMove) {
            for (reply in afterFirst.legalMoves()) {
                val afterReply = afterFirst.clone()
                if (afterReply.doMove(reply) && matches(afterReply) &&
                    confirmPromotion(first) && confirmPromotion(reply)
                ) {
                    if (twoMoves != null) return null
                    twoMoves = listOf(first, reply)
                }
            }
        }
        return twoMoves
    }

    internal fun recoverPosition(previous: Board, scanned: Board): Board? {
        val placement = scanned.fen.substringBefore(' ')
        if (previous.fen.substringBefore(' ') == placement) return previous
        val moves = inferScreenMoves(
            previous, boardToSquareStates(scanned), boardToSquareStates(previous), allowReply = true,
            confirmPromotion = { it.promotion == Piece.NONE || scanned.getPiece(it.to) == it.promotion }
        ) ?: return null
        val recovered = previous.clone()
        moves.forEach { recovered.doMove(it) }
        return recovered.takeIf { it.fen.substringBefore(' ') == placement }
    }

    /**
     * Tìm nước đi hợp lệ của đối thủ khiến bàn cờ sau khi đi khớp chính xác nhất với ảnh chụp màn hình.
     */
    fun inferOpponentMoveByBoardState(
        board: Board,
        observedStates: Array<SquareState>,
        changedGridIndices: List<Int>,
        playAsWhite: Boolean
    ): Move? {
        val changedSquares = changedGridIndices.map { idx ->
            gridToSquare(idx / 8, idx % 8, playAsWhite)
        }.toSet()

        val currentMatches = countMatchingSquares(boardToSquareStates(board), observedStates)
        var bestMove: Move? = null
        var bestScore = Int.MIN_VALUE

        for (move in board.legalMoves()) {
            val testBoard = board.clone()
            testBoard.doMove(move)
            val afterStates = boardToSquareStates(testBoard)
            val matches = countMatchingSquares(afterStates, observedStates)

            // Nước đi hợp lệ phải khớp tốt hơn trạng thái cũ và tối thiểu >= 60/64 ô
            if (matches < 60 || matches <= currentMatches) continue

            var score = matches * 100
            if (changedSquares.contains(move.from)) score += 20
            if (changedSquares.contains(move.to)) score += 20
            if (move.promotion == Piece.WHITE_QUEEN || move.promotion == Piece.BLACK_QUEEN) {
                score += 5
            }
            if (score > bestScore) {
                bestScore = score
                bestMove = move
            }
        }
        return bestMove
    }

    /**
     * Trích xuất đặc trưng RGB cho 64 ô bằng getPixels một lần.
     */
    fun extractFeaturesFromPixels(pixels: IntArray, width: Int, height: Int): Array<IntArray> {
        val features = Array(64) { IntArray(0) }
        val sqW = width / 8f
        val sqH = height / 8f
        val marginX = (sqW * 0.22f).toInt()
        val marginY = (sqH * 0.22f).toInt()
        val step = maxOf(2, (sqW / 8f).toInt())

        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val x1 = ((col * sqW).toInt() + marginX).coerceIn(0, width - 1)
                val y1 = ((row * sqH).toInt() + marginY).coerceIn(0, height - 1)
                val x2 = (((col + 1) * sqW).toInt() - marginX).coerceIn(x1 + 1, width)
                val y2 = (((row + 1) * sqH).toInt() - marginY).coerceIn(y1 + 1, height)

                val colsCount = (x2 - x1 + step - 1) / step
                val rowsCount = (y2 - y1 + step - 1) / step
                val samples = IntArray(colsCount * rowsCount)
                var idx = 0
                var y = y1
                while (y < y2) {
                    val rowOffset = y * width
                    var x = x1
                    while (x < x2) {
                        samples[idx++] = pixels[rowOffset + x]
                        x += step
                    }
                    y += step
                }
                features[row * 8 + col] = if (idx == samples.size) samples else samples.copyOf(idx)
            }
        }
        return features
    }

    /**
     * Tự động phát hiện bàn cờ 8x8 tràn viền (Duolingo / app không viền).
     */
    fun autoDetectBoardRect(bitmap: Bitmap): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        if (h < w) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return autoDetectBoardFromPixels(pixels, w, h)?.let { (x1, y1, x2, y2) ->
            Rect(x1, y1, x2, y2)
        }
    }

    fun autoDetectBoardFromPixels(pixels: IntArray, w: Int, h: Int): IntArray? {
        if (h < w) return null
        val sq = w / 8f
        val margin = maxOf(3, (sq * 0.10f).toInt())

        fun pixelLum(x: Int, y: Int): Int {
            val px = pixels[y * w + x]
            return ((px shr 16) and 0xFF) + ((px shr 8) and 0xFF) + (px and 0xFF)
        }

        fun checkerScore(y0: Int): Float {
            var score = 0f
            var activeRows = 0
            for (r in 0 until 8) {
                var rowScore = 0f
                for (c in 0 until 8) {
                    val ry1 = (y0 + r * sq + margin).toInt().coerceIn(0, h - 1)
                    val ry2 = (y0 + (r + 1) * sq - margin).toInt().coerceIn(ry1 + 1, h)
                    val cx1 = (c * sq + margin).toInt().coerceIn(0, w - 1)
                    val cx2 = ((c + 1) * sq - margin).toInt().coerceIn(cx1 + 1, w)
                    var lumSum = 0L
                    var cnt = 0
                    var y = ry1
                    while (y < ry2) {
                        var x = cx1
                        while (x < cx2) {
                            lumSum += pixelLum(x, y)
                            cnt++
                            x += 4
                        }
                        y += 4
                    }
                    val mean = if (cnt > 0) lumSum / (cnt * 3f) else 0f
                    rowScore += if ((r + c) % 2 == 0) mean else -mean
                }
                if (abs(rowScore) > 8f) activeRows++
                score += rowScore
            }

            var edgeScore = 0f
            for (r in 1 until 8) {
                val edgeY = (y0 + r * sq).toInt()
                if (edgeY - 3 >= 0 && edgeY + 3 < h) {
                    for (c in 0 until 8) {
                        val sx = (c * sq + sq * 0.5f).toInt().coerceIn(0, w - 1)
                        edgeScore += abs(pixelLum(sx, edgeY - 3) - pixelLum(sx, edgeY + 3)) / 3f
                    }
                }
            }
            return abs(score) * (0.5f + activeRows / 16f) + edgeScore * 0.6f
        }

        var bestY = 0
        var bestScore = -1f
        var y = 0
        while (y <= h - w) {
            val sc = checkerScore(y)
            if (sc > bestScore) {
                bestScore = sc
                bestY = y
            }
            y += 4
        }

        val startY = maxOf(0, bestY - 6)
        val endY = minOf(h - w, bestY + 6)
        for (yy in startY..endY) {
            val sc = checkerScore(yy)
            if (sc > bestScore) {
                bestScore = sc
                bestY = yy
            }
        }

        return if (bestScore > 40f) intArrayOf(0, bestY, w, bestY + w) else null
    }

    fun findChangedSquaresWithScores(
        prev: Array<IntArray>,
        curr: Array<IntArray>,
        threshold: Float = 10.0f,
        minChangedPixelRatio: Float = 0.25f
    ): List<Pair<Int, Float>> {
        val changed = mutableListOf<Pair<Int, Float>>()
        for (idx in 0 until 64) {
            val a = prev[idx]
            val b = curr[idx]
            val n = minOf(a.size, b.size)
            if (n == 0) continue
            var sum = 0L
            var changedPixels = 0
            for (i in 0 until n) {
                val c1 = a[i]
                val c2 = b[i]
                val dr = abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF))
                val dg = abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF))
                val db = abs((c1 and 0xFF) - (c2 and 0xFF))
                val pxDiff = (dr + dg + db) / 3f
                sum += dr + dg + db
                if (pxDiff >= 18f) {
                    changedPixels++
                }
            }
            val meanDiff = sum / (n * 3f)
            val ratio = changedPixels / n.toFloat()
            if (meanDiff >= threshold && ratio >= minChangedPixelRatio) {
                changed.add(idx to (meanDiff * (0.5f + ratio)))
            }
        }
        changed.sortByDescending { it.second }
        return changed
    }

    fun findChangedGridIndices(
        prev: Array<IntArray>,
        curr: Array<IntArray>,
        threshold: Float = 10.0f
    ): List<Int> {
        return findChangedSquaresWithScores(prev, curr, threshold, 0.25f).take(6).map { it.first }
    }

    fun didMoveTakeEffect(
        prev: Array<IntArray>,
        curr: Array<IntArray>,
        move: Move,
        playAsWhite: Boolean,
        threshold: Float = 8.0f
    ): Boolean {
        val fromIdx = squareToGridIndex(move.from, playAsWhite)
        val toIdx = squareToGridIndex(move.to, playAsWhite)
        val changed = findChangedSquaresWithScores(prev, curr, threshold, 0.20f).map { it.first }.toSet()
        return changed.contains(fromIdx) && changed.contains(toIdx)
    }

    /**
     * Xác nhận theo trạng thái thật trên màn hình xem nước đi (from -> to) đã thực sự hoàn tất chưa.
     */
    fun didMoveCompleteOnBoardState(
        observedStates: Array<SquareState>,
        move: Move,
        mySide: Side
    ): Boolean {
        val expectedMine = if (mySide == Side.WHITE) SquareState.WHITE_PIECE else SquareState.BLACK_PIECE
        return observedStates[move.from.ordinal] == SquareState.EMPTY &&
            observedStates[move.to.ordinal] == expectedMine
    }

    fun squareToGridIndex(sq: Square, playAsWhite: Boolean): Int {
        val fileIdx = sq.file.ordinal
        val rankIdx = sq.rank.ordinal
        val row = if (playAsWhite) 7 - rankIdx else rankIdx
        val col = if (playAsWhite) fileIdx else 7 - fileIdx
        return row * 8 + col
    }

    fun gridToSquare(row: Int, col: Int, playAsWhite: Boolean): Square {
        val fileIdx = if (playAsWhite) col else 7 - col
        val rankIdx = if (playAsWhite) 7 - row else row
        val fileChar = ('A'.code + fileIdx).toChar()
        val rankChar = ('1'.code + rankIdx).toChar()
        return Square.valueOf("$fileChar$rankChar")
    }

    fun squareToCenterPx(sq: Square, boardRect: Rect, playAsWhite: Boolean): Pair<Float, Float> {
        return squareToCenterPx(
            sq,
            boardRect.left.toFloat(),
            boardRect.top.toFloat(),
            boardRect.right.toFloat(),
            boardRect.bottom.toFloat(),
            playAsWhite
        )
    }

    fun squareToCenterPx(
        sq: Square,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        playAsWhite: Boolean
    ): Pair<Float, Float> {
        val fileIdx = sq.file.ordinal
        val rankIdx = sq.rank.ordinal
        val row = if (playAsWhite) 7 - rankIdx else rankIdx
        val col = if (playAsWhite) fileIdx else 7 - fileIdx
        val sqW = (right - left) / 8f
        val sqH = (bottom - top) / 8f
        val cx = left + (col + 0.5f) * sqW
        val cy = top + (row + 0.5f) * sqH
        return cx to cy
    }

    fun inferOpponentMove(
        board: Board,
        changedGridIndices: List<Int>,
        playAsWhite: Boolean
    ): Move? {
        if (changedGridIndices.size < 2) return null
        val changedSquares = changedGridIndices.map { idx ->
            gridToSquare(idx / 8, idx % 8, playAsWhite)
        }.toSet()

        var bestMove: Move? = null
        var bestScore = Int.MIN_VALUE

        for (move in board.legalMoves()) {
            val affected = mutableSetOf(move.from, move.to)
            val movingPiece = board.getPiece(move.from)

            if ((movingPiece == Piece.WHITE_KING || movingPiece == Piece.BLACK_KING) &&
                abs(move.from.file.ordinal - move.to.file.ordinal) == 2
            ) {
                val rank = move.from.rank
                if (move.to.file.ordinal == 6) {
                    affected.add(Square.encode(rank, File.FILE_H))
                    affected.add(Square.encode(rank, File.FILE_F))
                } else {
                    affected.add(Square.encode(rank, File.FILE_A))
                    affected.add(Square.encode(rank, File.FILE_D))
                }
            }

            if ((movingPiece == Piece.WHITE_PAWN || movingPiece == Piece.BLACK_PAWN) &&
                move.from.file != move.to.file &&
                board.getPiece(move.to) == Piece.NONE
            ) {
                affected.add(Square.encode(move.from.rank, move.to.file))
            }

            if (changedSquares.containsAll(affected)) {
                var score = affected.size * 10 - abs(changedSquares.size - affected.size)
                if (move.promotion == Piece.WHITE_QUEEN || move.promotion == Piece.BLACK_QUEEN) {
                    score += 5
                }
                if (score > bestScore) {
                    bestScore = score
                    bestMove = move
                }
            }
        }
        return bestMove
    }
}
