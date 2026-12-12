package com.nduct.chessbot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side
import java.io.StringReader
import java.io.Reader
import kotlin.math.abs
import kotlin.math.sqrt

class PieceClassifier(context: Context? = null) {

    private val templates = LinkedHashMap<Char, FloatArray>()
    private val builtInTemplates = LinkedHashMap<Char, FloatArray>()
    private val appContext = context?.applicationContext
    private var activeProfilePackage: String? = null
    private var profileLoaded = false

    init {
        if (appContext != null) {
            loadFromAssets(appContext)
        }
    }

    private fun loadFromAssets(context: Context) {
        runCatching { context.assets.open("duolingo_templates.txt").reader().use(::loadTemplates) }
    }

    internal fun loadTemplates(reader: Reader) {
        val loaded = parseTemplates(reader)
        templates.clear()
        templates.putAll(loaded)
        builtInTemplates.clear()
        builtInTemplates.putAll(loaded)
        activeProfilePackage = null
        profileLoaded = false
    }

    private fun parseTemplates(reader: Reader): LinkedHashMap<Char, FloatArray> {
        val loaded = LinkedHashMap<Char, FloatArray>()
        reader.buffered().forEachLine { line ->
            val parts = line.split(":", limit = 2)
            val piece = parts.first().singleOrNull()
            if (parts.size == 2 && piece != null && piece in "PNBRQKpnbrqk") {
                val signature = parts[1].split(",").mapNotNull(String::toFloatOrNull).toFloatArray()
                if (signature.size == 400) loaded[piece] = signature
            }
        }
        return loaded
    }

    /** Load a saved set of piece shapes for the chess app currently on screen. */
    fun useProfile(packageName: String?) {
        val normalizedPackage = normalizePackageName(packageName)
        if (profileLoaded && activeProfilePackage == normalizedPackage) return

        val preferences = profilePreferences()
        val saved = normalizedPackage?.let { preferences?.getString(profileKey(it), null) }
            ?: preferences?.getString(profileKey(null), null)
        val profile = saved?.let { runCatching { parseTemplates(StringReader(it)) }.getOrNull() }
            ?.takeIf { it.size == 12 }

        templates.clear()
        templates.putAll(profile ?: builtInTemplates)
        activeProfilePackage = normalizedPackage
        profileLoaded = true
    }

    fun hasProfile(packageName: String?): Boolean {
        val normalizedPackage = normalizePackageName(packageName)
        if (normalizedPackage == DUOLINGO_PACKAGE && builtInTemplates.size == 12) return true
        val preferences = profilePreferences()
        return preferences?.contains(profileKey(normalizedPackage)) == true ||
            (normalizedPackage != null && preferences?.contains(profileKey(null)) == true)
    }

    private fun profilePreferences() = appContext?.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)

    private fun profileKey(packageName: String?) = "pieces:${normalizePackageName(packageName) ?: "default"}"

    private fun normalizePackageName(packageName: String?): String? = packageName
        ?.trim()
        ?.takeIf { value -> value.isNotEmpty() && value.length <= 200 && value.all { it.isLetterOrDigit() || it in "._-" } }

    private fun serializeTemplates(source: Map<Char, FloatArray>): String = buildString {
        source.forEach { (piece, signature) ->
            append(piece).append(':')
            append(signature.joinToString(","))
            append('\n')
        }
    }

    fun setTemplates(custom: Map<Char, FloatArray>) {
        templates.clear()
        templates.putAll(custom)
        activeProfilePackage = null
        profileLoaded = true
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
    fun learnFromStartingBoard(
        bitmap: Bitmap,
        boardRect: Rect,
        playAsWhite: Boolean,
        packageName: String? = activeProfilePackage
    ): Boolean {
        if (boardRect.width() < 64 || boardRect.height() < 64 ||
            boardRect.left < 0 || boardRect.top < 0 ||
            boardRect.right > bitmap.width || boardRect.bottom > bitmap.height
        ) return false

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

        if (newMap.size != 12 || newMap.values.any { signature ->
                signature.sumOf { (it * it).toDouble() } < 1e-6
            }
        ) return false

        templates.clear()
        templates.putAll(newMap)
        val normalizedPackage = normalizePackageName(packageName)
        profilePreferences()?.edit()
            ?.putString(profileKey(normalizedPackage), serializeTemplates(newMap))
            ?.apply()
        activeProfilePackage = normalizedPackage
        profileLoaded = true
        return true
    }

    /**
     * Nhận diện toàn bộ thế cờ 8x8 hiện tại trên màn hình thành chuỗi FEN hoàn chỉnh.
     * Trả về null nếu chưa có mẫu hoặc thế cờ nhận được không hợp lệ (ví dụ thiếu Vua).
     */
    data class FenRecognition(val fen: String, val confidence: Float, val whiteAtBottom: Boolean)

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
        turnSide: Side?
    ): FenRecognition? {
        val w = boardRect.width()
        val h = boardRect.height()
        if (w < 64 || h < 64 || boardRect.left < 0 || boardRect.top < 0 ||
            boardRect.right > bitmap.width || boardRect.bottom > bitmap.height) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, boardRect.left, boardRect.top, w, h)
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
        turnSide: Side?
    ): FenRecognition? {
        if (!hasTemplates() || width < 64 || height < 64 || width.toLong() * height != pixels.size.toLong()) {
            return null
        }
        val screenPieces = CharArray(64) { '.' }
        var similaritySum = 0f
        var pieceCount = 0
        for (row in 0 until 8) for (col in 0 until 8) {
            val left = col * width / 8
            val top = row * height / 8
            val right = (col + 1) * width / 8
            val bottom = (row + 1) * height / 8
            val foreground = foregroundLuma(pixels, width, left, top, right, bottom) ?: continue
            val signature = computePatchSignature(pixels, width, left, top, right, bottom)
            val colorBias = ((foreground - 151f) / 90f).coerceIn(-1f, 1f) * 0.22f
            var bestPiece = '.'
            var bestScore = Float.NEGATIVE_INFINITY
            var secondScore = Float.NEGATIVE_INFINITY
            var bestSimilarity = 0f
            for ((piece, template) in templates) {
                var similarity = 0f
                for (i in signature.indices) similarity += signature[i] * template[i]
                val score = similarity + if (piece.isUpperCase()) colorBias else -colorBias
                if (score > bestScore) {
                    secondScore = bestScore
                    bestScore = score
                    bestSimilarity = similarity
                    bestPiece = piece
                } else {
                    secondScore = maxOf(secondScore, score)
                }
            }
            if (bestSimilarity < 0.32f || bestScore - secondScore < 0.02f) return null
            screenPieces[row * 8 + col] = bestPiece
            similaritySum += bestSimilarity
            pieceCount++
        }

        val whiteAtBottom = if (turnSide == null) detectOpeningOrientation(screenPieces) ?: playAsWhite else playAsWhite
        val cells = if (whiteAtBottom) screenPieces else screenPieces.reversedArray()
        if (cells.count { it == 'K' } != 1 || cells.count { it == 'k' } != 1 ||
            cells.count { it.isUpperCase() } > 16 || cells.count { it.isLowerCase() } > 16 ||
            cells.count { it == 'P' } > 8 || cells.count { it == 'p' } > 8 ||
            cells.indices.any { (it < 8 || it >= 56) && cells[it].lowercaseChar() == 'p' }) return null
        val whiteKing = cells.indexOf('K')
        val blackKing = cells.indexOf('k')
        if (abs(whiteKing / 8 - blackKing / 8) <= 1 && abs(whiteKing % 8 - blackKing % 8) <= 1) return null

        val placement = buildString {
            for (row in 0 until 8) {
                if (row > 0) append('/')
                var empty = 0
                for (col in 0 until 8) {
                    val piece = cells[row * 8 + col]
                    if (piece == '.') {
                        empty++
                    } else {
                        if (empty > 0) append(empty)
                        append(piece)
                        empty = 0
                    }
                }
                if (empty > 0) append(empty)
            }
        }
        val side = turnSide ?: if (whiteAtBottom) Side.WHITE else Side.BLACK
        val turnChar = if (side == Side.WHITE) 'w' else 'b'
        // The overlay restores history-dependent fields when it can match a tracked position.
        val fen = "$placement $turnChar - - 0 1"
        return runCatching {
            Board().loadFromFen(fen)
            FenRecognition(fen, similaritySum / pieceCount, whiteAtBottom)
        }.getOrNull()
    }

    /**
     * Nhận diện FEN chi tiết với thêm thông tin: vị trí tốt phong tiềm năng, độ tin cậy từng ô.
     * Hữu ích cho việc xác định ô phong tốt và xác thực nước đi.
     */
    data class DetailedFenRecognition(
        val fen: String,
        val confidence: Float,
        val whiteAtBottom: Boolean,
        val squareConfidences: FloatArray, // 64 giá trị độ tin cậy
        val potentialPromotionSquares: List<Int> // các chỉ số ô (0-63) có tốt đối phương sắp phong
    ) {
        fun toBasic(): FenRecognition = FenRecognition(fen, confidence, whiteAtBottom)
    }

    /**
     * Nhận diện FEN với thông tin chi tiết, trả về null nếu không đủ tin cậy.
     */
    fun recognizeFenDetailed(
        bitmap: Bitmap,
        boardRect: Rect,
        playAsWhite: Boolean,
        turnSide: Side?
    ): DetailedFenRecognition? {
        val w = boardRect.width()
        val h = boardRect.height()
        if (w < 64 || h < 64 || boardRect.left < 0 || boardRect.top < 0 ||
            boardRect.right > bitmap.width || boardRect.bottom > bitmap.height) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, boardRect.left, boardRect.top, w, h)
        return recognizeFenDetailedFromPixels(pixels, w, h, playAsWhite, turnSide)
    }

    fun recognizeFenDetailedFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        playAsWhite: Boolean,
        turnSide: Side?
    ): DetailedFenRecognition? {
        if (!hasTemplates() || width < 64 || height < 64 || width.toLong() * height != pixels.size.toLong()) {
            return null
        }
        val screenPieces = CharArray(64) { '.' }
        val squareConfidences = FloatArray(64) { 0f }
        var similaritySum = 0f
        var pieceCount = 0
        for (row in 0 until 8) for (col in 0 until 8) {
            val left = col * width / 8
            val top = row * height / 8
            val right = (col + 1) * width / 8
            val bottom = (row + 1) * height / 8
            val foreground = foregroundLuma(pixels, width, left, top, right, bottom) ?: continue
            val signature = computePatchSignature(pixels, width, left, top, right, bottom)
            val colorBias = ((foreground - 151f) / 90f).coerceIn(-1f, 1f) * 0.22f
            var bestPiece = '.'
            var bestScore = Float.NEGATIVE_INFINITY
            var secondScore = Float.NEGATIVE_INFINITY
            var bestSimilarity = 0f
            for ((piece, template) in templates) {
                var similarity = 0f
                for (i in signature.indices) similarity += signature[i] * template[i]
                val score = similarity + if (piece.isUpperCase()) colorBias else -colorBias
                if (score > bestScore) {
                    secondScore = bestScore
                    bestScore = score
                    bestSimilarity = similarity
                    bestPiece = piece
                } else {
                    secondScore = maxOf(secondScore, score)
                }
            }
            val gIdx = row * 8 + col
            if (bestSimilarity < 0.32f || bestScore - secondScore < 0.02f) {
                squareConfidences[gIdx] = 0f
            } else {
                screenPieces[gIdx] = bestPiece
                squareConfidences[gIdx] = bestSimilarity
                similaritySum += bestSimilarity
                pieceCount++
            }
        }

        val whiteAtBottom = if (turnSide == null) detectOpeningOrientation(screenPieces) ?: playAsWhite else playAsWhite
        val cells = if (whiteAtBottom) screenPieces else screenPieces.reversedArray()
        val orientedConfidences = if (whiteAtBottom) squareConfidences else squareConfidences.reversedArray()

        if (cells.count { it == 'K' } != 1 || cells.count { it == 'k' } != 1 ||
            cells.count { it.isUpperCase() } > 16 || cells.count { it.isLowerCase() } > 16 ||
            cells.count { it == 'P' } > 8 || cells.count { it == 'p' } > 8 ||
            cells.indices.any { (it < 8 || it >= 56) && cells[it].lowercaseChar() == 'p' }) return null
        val whiteKing = cells.indexOf('K')
        val blackKing = cells.indexOf('k')
        if (abs(whiteKing / 8 - blackKing / 8) <= 1 && abs(whiteKing % 8 - blackKing % 8) <= 1) return null

        val placement = buildString {
            for (row in 0 until 8) {
                if (row > 0) append('/')
                var empty = 0
                for (col in 0 until 8) {
                    val piece = cells[row * 8 + col]
                    if (piece == '.') {
                        empty++
                    } else {
                        if (empty > 0) append(empty)
                        append(piece)
                        empty = 0
                    }
                }
                if (empty > 0) append(empty)
            }
        }
        val side = turnSide ?: if (whiteAtBottom) Side.WHITE else Side.BLACK
        val turnChar = if (side == Side.WHITE) 'w' else 'b'
        val fen = "$placement $turnChar - - 0 1"

        val promoSquares = mutableListOf<Int>()
        val myPawn = if (side == Side.WHITE) 'P' else 'p'
        val oppPawn = if (side == Side.WHITE) 'p' else 'P'
        val promoRank = if (side == Side.WHITE) 7 else 0
        for (file in 0 until 8) {
            val sqIdx = promoRank * 8 + file
            if (cells[sqIdx] == myPawn) {
                promoSquares.add(sqIdx)
            }
        }

        return runCatching {
            Board().loadFromFen(fen)
            DetailedFenRecognition(
                fen = fen,
                confidence = if (pieceCount > 0) similaritySum / pieceCount else 0f,
                whiteAtBottom = whiteAtBottom,
                squareConfidences = orientedConfidences,
                potentialPromotionSquares = promoSquares
            )
        }.getOrNull()
    }

    private fun detectOpeningOrientation(pieces: CharArray): Boolean? {
        fun matches(rank: Int, expected: String): Boolean {
            val offset = rank * 8
            return pieces[offset + 3] == expected[3] && pieces[offset + 4] == expected[4] &&
                expected.indices.count { pieces[offset + it] == expected[it] } >= 6
        }
        return when {
            matches(0, "rnbqkbnr") && matches(7, "RNBQKBNR") -> true
            matches(0, "RNBKQBNR") && matches(7, "rnbkqbnr") -> false
            else -> null
        }
    }

    private fun foregroundLuma(
        pixels: IntArray, stride: Int, left: Int, top: Int, right: Int, bottom: Int
    ): Int? {
        fun sample(x: Int, y: Int): Int =
            pixels[(top + y * (bottom - top) / 24) * stride + left + x * (right - left) / 24]
        fun channel(pixel: Int, shift: Int) = (pixel shr shift) and 255
        val corners = intArrayOf(sample(3, 3), sample(20, 3), sample(3, 20), sample(20, 20))
        fun background(shift: Int): Int {
            val values = corners.map { channel(it, shift) }.sorted()
            return (values[1] + values[2]) / 2
        }
        val red = background(16)
        val green = background(8)
        val blue = background(0)
        val luma = IntArray(18 * 18)
        var count = 0
        for (y in 3..20) for (x in 3..20) {
            val pixel = sample(x, y)
            val r = channel(pixel, 16)
            val g = channel(pixel, 8)
            val b = channel(pixel, 0)
            if (maxOf(abs(r - red), abs(g - green), abs(b - blue)) >= 14) {
                luma[count++] = (r + g + b) / 3
            }
        }
        if (count < 24) return null
        luma.sort(0, count)
        return luma[count * 2 / 3]
    }

    companion object {
        private const val PROFILE_PREFS = "piece_classifier_profiles"
        private const val DUOLINGO_PACKAGE = "com.duolingo"
    }
}
