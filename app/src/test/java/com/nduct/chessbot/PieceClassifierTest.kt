package com.nduct.chessbot

import com.github.bhlangonijr.chesslib.Board
import java.io.DataInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PieceClassifierTest {
    private val classifier = PieceClassifier().apply {
        File("src/main/assets/duolingo_templates.txt").reader().use(::loadTemplates)
    }
    private val size = 360
    private val square = size / 8

    private fun boardPixels(): IntArray {
        val resource = requireNotNull(javaClass.getResourceAsStream("/duolingo-dark-e4.argb.gz"))
        return DataInputStream(GZIPInputStream(resource)).use { input -> IntArray(size * size) { input.readInt() } }
    }

    @Test
    fun readsDarkThemeWithBlackAtBottomEvenWhenWhiteIsSelected() {
        val pixels = boardPixels()
        val dimmed = IntArray(pixels.size) { index ->
            val pixel = pixels[index]
            val red = ((pixel shr 16) and 255) * 4 / 5
            val green = ((pixel shr 8) and 255) * 4 / 5
            val blue = (pixel and 255) * 4 / 5
            (255 shl 24) or (red shl 16) or (green shl 8) or blue
        }
        for (frame in listOf(pixels, dimmed)) {
            val result = requireNotNull(classifier.recognizeFenFromPixelsWithScore(frame, size, size, true, null))
            assertFalse(result.whiteAtBottom)
            assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b - - 0 1", result.fen)
        }
    }

    @Test
    fun readsWhiteB3FromDarkThemeAndRecoversBlackTurn() {
        val original = boardPixels()
        val pixels = original.copyOf()
        fun copySquare(fromRow: Int, fromCol: Int, toRow: Int, toCol: Int) {
            for (y in 0 until square) {
                val source = (fromRow * square + y) * size + fromCol * square
                val target = (toRow * square + y) * size + toCol * square
                original.copyInto(pixels, target, source, source + square)
            }
        }
        copySquare(3, 3, 2, 6) // e4 pawn to b3, same square color
        copySquare(1, 5, 1, 3) // restore e2 with another pawn on the same square color
        copySquare(3, 2, 1, 6) // clear b2
        copySquare(3, 1, 3, 3) // clear e4

        val result = requireNotNull(classifier.recognizeFenFromPixelsWithScore(pixels, size, size, true, null))
        val scanned = Board().apply { loadFromFen(result.fen) }
        val restored = requireNotNull(BoardTracker().recoverPosition(Board(), scanned))
        assertEquals("rnbqkbnr/pppppppp/8/8/8/1P6/P1PPPPPP/RNBQKBNR b KQkq - 0 1", restored.fen)
    }

    @Test
    fun rejectsBoardWithMissingKing() {
        val pixels = boardPixels()
        val empty = pixels[(3 * square + square / 2) * size + 1 * square + square / 2]
        for (y in 7 * square until size) {
            pixels.fill(empty, y * size + 3 * square, y * size + 4 * square)
        }
        assertNull(classifier.recognizeFenFromPixelsWithScore(pixels, size, size, false, null))
    }
}
