package com.nduct.chessbot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.abs
import kotlin.math.sqrt

class PieceClassifier(context: Context? = null) {

    private val templates = LinkedHashMap<Char, FloatArray>()

    init {
        if (context != null) {
            loadFromAssets(context)
        }
    }

    private fun loadFromAssets(context: Context) {
        try {
            context.assets.open("duolingo_templates.txt").use { stream ->
                BufferedReader(InputStreamReader(stream)).use { reader ->
                    reader.forEachLine { line ->
                        val parts = line.split(":")
                        if (parts.size == 2 && parts[0].length == 1) {
                            val ch = parts[0][0]
                            val floats = parts[1].split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray()
                            if (floats.size == 400) {
                                templates[ch] = floats
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun setTemplates(custom: Map<Char, FloatArray>) {
        templates.clear()
        templates.putAll(custom)
    }

    fun hasTemplates(): Boolean = templates.size == 12

    /**
     * Trích xuất signature 20x20 chuẩn hóa (Zero-Mean Unit-Variance) của foreground quân cờ trong 1 ô.
     */
    fun computePatchSignature(
        pixels: IntArray,
        imgW: Int,
        sqX1: Int,
        sqY1: Int,
        sqX2: Int,
        sqY2: Int
    ): FloatArray {
        val sw = (sqX2 - sqX1).coerceAtLeast(8)
        val sh = (sqY2 - sqY1).coerceAtLeast(8)

        // Lấy màu nền từ vùng 14%..20% sát 4 góc ô để tránh viền ngoài cùng
        val b = maxOf(2, (minOf(sw, sh) * 0.14f).toInt())
        val cornerLums = ArrayList<Int>(32)
        val rxStarts = listOf(sqX1 + b, sqX2 - b - 3)
        val ryStarts = listOf(sqY1 + b, sqY2 - b - 3)
        for (ry in ryStarts) {
            for (rx in rxStarts) {
                for (dy in 0..2) {
                    val py = (ry + dy).coerceIn(sqY1, sqY2 - 1)
                    val off = py * imgW
                    for (dx in 0..2) {
                        val px = (rx + dx).coerceIn(sqX1, sqX2 - 1)
                        val c = pixels[off + px]
                        cornerLums.add((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3)
                    }
                }
            }
        }
        cornerLums.sort()
        val bg = if (cornerLums.isNotEmpty()) cornerLums[cornerLums.size / 2].toFloat() else 35f

        val mX = maxOf(2, (sw * 0.15f).toInt())
        val mY = maxOf(2, (sh * 0.15f).toInt())
        val cx1 = sqX1 + mX
        val cy1 = sqY1 + mY
        val cw = (sqX2 - mX - cx1).coerceAtLeast(4)
        val ch = (sqY2 - mY - cy1).coerceAtLeast(4)

        val vec = FloatArray(400)
        var sum = 0.0
        for (gy in 0 until 20) {
            val yStart = cy1 + (gy * ch) / 20
            val yEnd = maxOf(yStart + 1, cy1 + ((gy + 1) * ch) / 20)
            for (gx in 0 until 20) {
                val xStart = cx1 + (gx * cw) / 20
                val xEnd = maxOf(xStart + 1, cx1 + ((gx + 1) * cw) / 20)
                var acc = 0f
                var cnt = 0
                for (yy in yStart until yEnd) {
                    val rowOff = yy * imgW
                    for (xx in xStart until xEnd) {
                        val c = pixels[rowOff + xx]
                        val lum = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f
                        acc += abs(lum - bg)
                        cnt++
                    }
                }
                val v = if (cnt > 0) acc / cnt else 0f
                vec[gy * 20 + gx] = v
                sum += v
            }
        }

        val mean = (sum / 400.0).toFloat()
        var normSq = 0.0
        for (i in 0 until 400) {
            vec[i] -= mean
            normSq += vec[i] * vec[i]
        }
        val norm = sqrt(normSq).toFloat()
        if (norm > 1e-5f) {
            for (i in 0 until 400) vec[i] /= norm
        }
        return vec
    }

    /**
     * Tự động học bộ mẫu 12 quân từ bàn cờ chuẩn ban đầu trên bất kỳ app nào (khi đứng ở đầu ván).
     */
    fun learnFromStartingBoard(bitmap: Bitmap, boardRect: Rect, playAsWhite: Boolean): Boolean {
        val left = boardRect.left.coerceIn(0, bitmap.width - 1)
        val top = boardRect.top.coerceIn(0, bitmap.height - 1)
        val right = boardRect.right.coerceIn(left + 8, bitmap.width)
        val bottom = boardRect.bottom.coerceIn(top + 8, bitmap.height)
        val w = right - left
        val h = bottom - top
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)

        val sqW = w / 8f
        val sqH = h / 8f
        fun sig(r: Int, c: Int): FloatArray {
            return computePatchSignature(
                pixels, w,
                (c * sqW).toInt(), (r * sqH).toInt(),
                ((c + 1) * sqW).toInt(), ((r + 1) * sqH).toInt()
            )
        }

        fun avgVec(coords: List<Pair<Int, Int>>): FloatArray {
            val out = FloatArray(400)
            for ((r, c) in coords) {
                val s = sig(r, c)
                for (i in 0 until 400) out[i] += s[i]
            }
            var normSq = 0.0
            for (i in 0 until 400) normSq += out[i] * out[i]
            val norm = sqrt(normSq).toFloat()
            if (norm > 1e-5f) for (i in 0 until 400) out[i] /= norm
            return out
        }

        val topIsBlack = playAsWhite
        val topChars = if (topIsBlack) listOf('r', 'n', 'b', 'q', 'k', 'p') else listOf('R', 'N', 'B', 'K', 'Q', 'P')
        val botChars = if (topIsBlack) listOf('R', 'N', 'B', 'Q', 'K', 'P') else listOf('r', 'n', 'b', 'k', 'q', 'p')

        val newMap = LinkedHashMap<Char, FloatArray>()
        // Hàng 0 & 1
        newMap[topChars[0]] = avgVec(listOf(0 to 0, 0 to 7))
        newMap[topChars[1]] = avgVec(listOf(0 to 1, 0 to 6))
        newMap[topChars[2]] = avgVec(listOf(0 to 2, 0 to 5))
        newMap[topChars[3]] = avgVec(listOf(0 to 3))
        newMap[topChars[4]] = avgVec(listOf(0 to 4))
        newMap[topChars[5]] = avgVec(listOf(1 to 0, 1 to 1, 1 to 2, 1 to 5))

        // Hàng 7 & 6
        newMap[botChars[0]] = avgVec(listOf(7 to 0, 7 to 7))
        newMap[botChars[1]] = avgVec(listOf(7 to 1, 7 to 6))
        newMap[botChars[2]] = avgVec(listOf(7 to 2, 7 to 5))
        newMap[botChars[3]] = avgVec(listOf(7 to 3))
        newMap[botChars[4]] = avgVec(listOf(7 to 4))
        newMap[botChars[5]] = avgVec(listOf(6 to 0, 6 to 1, 6 to 2, 6 to 5))

        templates.clear()
        templates.putAll(newMap)
        return true
    }

    /**
     * Nhận diện toàn bộ thế cờ 8x8 hiện tại trên màn hình thành chuỗi FEN hoàn chỉnh.
     * Trả về null nếu chưa có mẫu hoặc thế cờ nhận được không hợp lệ (ví dụ thiếu Vua).
     */
    data class FenRecognition(val fen: String, val confidence: Float)

    fun recognizeFen(
        bitmap: Bitmap,
        boardRect: Rect,
        playAsWhite: Boolean,
        turnSide: Side
    ): String? {
        return recognizeFenWithScore(bitmap, boardRect, playAsWhite, turnSide)?.fen
    }

    fun recognizeFenWithScore(
        bitmap: Bitmap,
        boardRect: Rect,
        playAsWhite: Boolean,
        turnSide: Side
    ): FenRecognition? {
        if (templates.isEmpty()) return null
        val left = boardRect.left.coerceIn(0, bitmap.width - 1)
        val top = boardRect.top.coerceIn(0, bitmap.height - 1)
        val right = boardRect.right.coerceIn(left + 8, bitmap.width)
        val bottom = boardRect.bottom.coerceIn(top + 8, bitmap.height)
        val w = right - left
        val h = bottom - top
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)
        return recognizeFenFromPixelsWithScore(pixels, w, h, playAsWhite, turnSide)
    }

    fun recognizeFenFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        playAsWhite: Boolean,
        turnSide: Side
    ): String? {
        return recognizeFenFromPixelsWithScore(pixels, width, height, playAsWhite, turnSide)?.fen
    }

    fun recognizeFenFromPixelsWithScore(
        pixels: IntArray,
        width: Int,
        height: Int,
        playAsWhite: Boolean,
        turnSide: Side
    ): FenRecognition? {
        if (templates.isEmpty()) return null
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
                val idx = row * 8 + col
                val n = lums.size
                if (n == 0) continue
                val mean = sum / n
                var varSum = 0.0
                for (v in lums) {
                    val d = v - mean
                    varSum += d * d
                }
                stds[idx] = sqrt(varSum / n).toFloat()
                lums.sort()
                p90s[idx] = lums[((n - 1) * 0.90f).toInt().coerceIn(0, n - 1)].toFloat()
            }
        }

        val occupiedP90s = ArrayList<Float>()
        for (i in 0 until 64) {
            if (stds[i] >= 12.0f && p90s[i] >= 75.0f) occupiedP90s.add(p90s[i])
        }
        val colorSplit = if (occupiedP90s.size >= 2) {
            val minP = occupiedP90s.minOrNull() ?: 110f
            val maxP = occupiedP90s.maxOrNull() ?: 210f
            if (maxP - minP > 30f) (minP + maxP) / 2f else 160f
        } else {
            160f
        }

        // Grid 8x8 theo chuẩn FEN (row=0 là rank 8, col=0 là file a)
        val fenGrid = Array(8) { CharArray(8) { '.' } }
        var whiteKings = 0
        var blackKings = 0
        var simSum = 0f
        var pieceCount = 0

        for (screenRow in 0 until 8) {
            for (screenCol in 0 until 8) {
                val gIdx = screenRow * 8 + screenCol
                if (stds[gIdx] < 12.0f || p90s[gIdx] < 75.0f) continue

                val isWhite = p90s[gIdx] >= colorSplit
                val sig = computePatchSignature(
                    pixels, width,
                    (screenCol * sqW).toInt(), (screenRow * sqH).toInt(),
                    ((screenCol + 1) * sqW).toInt(), ((screenRow + 1) * sqH).toInt()
                )

                var bestChar = '.'
                var bestSim = -1f
                for ((ch, tvec) in templates) {
                    if (ch.isUpperCase() != isWhite) continue
                    var dot = 0f
                    for (i in 0 until 400) dot += sig[i] * tvec[i]
                    if (dot > bestSim) {
                        bestSim = dot
                        bestChar = ch
                    }
                }
                if (bestSim < 0.25f) continue

                simSum += bestSim
                pieceCount++

                val fenRow = if (playAsWhite) screenRow else 7 - screenRow
                val fenCol = if (playAsWhite) screenCol else 7 - screenCol
                fenGrid[fenRow][fenCol] = bestChar
                if (bestChar == 'K') whiteKings++
                if (bestChar == 'k') blackKings++
            }
        }

        if (whiteKings != 1 || blackKings != 1) return null

        val sb = StringBuilder()
        for (r in 0 until 8) {
            var emptyCount = 0
            for (c in 0 until 8) {
                val ch = fenGrid[r][c]
                if (ch == '.') {
                    emptyCount++
                } else {
                    if (emptyCount > 0) {
                        sb.append(emptyCount)
                        emptyCount = 0
                    }
                    sb.append(ch)
                }
            }
            if (emptyCount > 0) sb.append(emptyCount)
            if (r < 7) sb.append('/')
        }

        // Quyền nhập thành hợp lệ dựa trên vị trí Vua & Xe hiện tại
        val castling = StringBuilder()
        if (fenGrid[7][4] == 'K') {
            if (fenGrid[7][7] == 'R') castling.append('K')
            if (fenGrid[7][0] == 'R') castling.append('Q')
        }
        if (fenGrid[0][4] == 'k') {
            if (fenGrid[0][7] == 'r') castling.append('k')
            if (fenGrid[0][0] == 'r') castling.append('q')
        }
        val castlingStr = if (castling.isEmpty()) "-" else castling.toString()
        val turnChar = if (turnSide == Side.WHITE) "w" else "b"
        val fen = "$sb $turnChar $castlingStr - 0 1"

        return try {
            val testBoard = Board()
            testBoard.loadFromFen(fen)
            if (testBoard.legalMoves().isEmpty()) null else FenRecognition(
                fen = fen,
                confidence = if (pieceCount > 0) simSum / pieceCount else 0f
            )
        } catch (_: Exception) {
            null
        }
    }
}
