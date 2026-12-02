package com.nduct.chessbot

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTrackerTest {

    private val tracker = BoardTracker()

    @Test
    fun testAutoDetectBoardFromPixels() {
        val w = 720
        val h = 1600
        val pixels = IntArray(w * h) { 0xFF131F24.toInt() }
        val y0 = 568
        val sq = w / 8
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val color = if ((r + c) % 2 == 0) 0xFF33444C.toInt() else 0xFF1F2B30.toInt()
                for (yy in (y0 + r * sq) until (y0 + (r + 1) * sq)) {
                    for (xx in (c * sq) until ((c + 1) * sq)) {
                        pixels[yy * w + xx] = color
                    }
                }
            }
        }
        val detected = tracker.autoDetectBoardFromPixels(pixels, w, h)
        assertNotNull(detected)
        assertEquals(0, detected!![0])
        assertTrue(kotlin.math.abs(detected[1] - y0) <= 8)
        assertEquals(w, detected[2])
    }

    @Test
    fun testSquareCenterMappingWhiteAndBlack() {
        val (wx, wy) = tracker.squareToCenterPx(Square.E2, 0f, 568f, 720f, 1288f, true)
        val (wx4, wy4) = tracker.squareToCenterPx(Square.E4, 0f, 568f, 720f, 1288f, true)
        assertEquals(wx, wx4, 0.1f)
        assertTrue(wy > wy4)

        val (bx, by) = tracker.squareToCenterPx(Square.E2, 0f, 568f, 720f, 1288f, false)
        val (bx4, by4) = tracker.squareToCenterPx(Square.E4, 0f, 568f, 720f, 1288f, false)
        assertEquals(bx, bx4, 0.1f)
        assertTrue(by < by4)
    }

    @Test
    fun testInferOpponentNormalAndCastlingMove() {
        val board = Board()
        val e2Idx = tracker.squareToGridIndex(Square.E2, false)
        val e4Idx = tracker.squareToGridIndex(Square.E4, false)
        val move = tracker.inferOpponentMove(board, listOf(e2Idx, e4Idx), false)
        assertEquals(Move(Square.E2, Square.E4), move)

        // Kiểm tra nhập thành cánh vua của Trắng
        val castleBoard = Board()
        castleBoard.loadFromFen("r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 2 3")
        val indices = listOf(
            tracker.squareToGridIndex(Square.E1, false),
            tracker.squareToGridIndex(Square.G1, false),
            tracker.squareToGridIndex(Square.H1, false),
            tracker.squareToGridIndex(Square.F1, false)
        )
        val castleMove = tracker.inferOpponentMove(castleBoard, indices, false)
        assertEquals(Move(Square.E1, Square.G1), castleMove)
    }

    @Test
    fun testDidMoveTakeEffect() {
        val size = 720
        val pixels1 = IntArray(size * size) { 0xFF202020.toInt() }
        val f1 = tracker.extractFeaturesFromPixels(pixels1, size, size)

        val move = Move(Square.E2, Square.E4)
        assertFalse(tracker.didMoveTakeEffect(f1, f1, move, true))

        val pixels2 = pixels1.copyOf()
        val sq = size / 8
        // Tô đổi màu ô e2 (row 6, col 4) và e4 (row 4, col 4)
        for (row in listOf(6, 4)) {
            for (y in (row * sq + 20) until ((row + 1) * sq - 20)) {
                for (x in (4 * sq + 20) until (5 * sq - 20)) {
                    pixels2[y * size + x] = 0xFFFFFFFF.toInt()
                }
            }
        }
        val f2 = tracker.extractFeaturesFromPixels(pixels2, size, size)
        assertTrue(tracker.didMoveTakeEffect(f1, f2, move, true))
    }

    @Test
    fun testHintDotIgnoredByPixelRatioFilter() {
        val size = 720
        val pixels1 = IntArray(size * size) { 0xFF202020.toInt() }
        val f1 = tracker.extractFeaturesFromPixels(pixels1, size, size)

        val pixels2 = pixels1.copyOf()
        val sq = size / 8
        // Vẽ một chấm gợi ý rất nhỏ ở giữa ô d4 (row 4, col 3) -> chiếm < 15% diện tích
        val cy = 4 * sq + sq / 2
        val cx = 3 * sq + sq / 2
        for (y in (cy - 5)..(cy + 5)) {
            for (x in (cx - 5)..(cx + 5)) {
                pixels2[y * size + x] = 0xFF708090.toInt()
            }
        }
        val f2 = tracker.extractFeaturesFromPixels(pixels2, size, size)
        val changed = tracker.findChangedGridIndices(f1, f2)
        assertFalse(changed.contains(4 * 8 + 3))
    }

    @Test
    fun testAnalyzeBoardStateAndInferMove() {
        val size = 720
        val sq = size / 8
        val pixels = IntArray(size * size) { 0xFF1C282E.toInt() } // nền tối

        // Vẽ bàn cờ: hàng 0,1 có quân Đen (xám 100), hàng 6,7 có quân Trắng (trắng 230)
        fun drawPiece(row: Int, col: Int, color: Int) {
            for (y in (row * sq + 20) until ((row + 1) * sq - 20)) {
                for (x in (col * sq + 20) until ((col + 1) * sq - 20)) {
                    pixels[y * size + x] = color
                }
            }
        }

        for (r in 0..1) for (c in 0..7) drawPiece(r, c, 0xFF607078.toInt())
        for (r in 6..7) for (c in 0..7) drawPiece(r, c, 0xFFE6ECF0.toInt())

        val stateStart = tracker.analyzeBoardStateFromPixels(pixels, size, size, true)
        val board = Board()
        assertEquals(64, tracker.countMatchingSquares(tracker.boardToSquareStates(board), stateStart))

        // Giả lập Trắng đi e2 -> e4 (row 6 col 4 thành trống, row 4 col 4 thành quân Trắng)
        for (y in (6 * sq + 16) until (7 * sq - 16)) {
            for (x in (4 * sq + 16) until (5 * sq - 16)) {
                pixels[y * size + x] = 0xFF1C282E.toInt()
            }
        }
        drawPiece(4, 4, 0xFFE6ECF0.toInt())

        val stateAfterE4 = tracker.analyzeBoardStateFromPixels(pixels, size, size, true)
        val e2e4 = Move(Square.E2, Square.E4)
        assertTrue(tracker.didMoveCompleteOnBoardState(stateAfterE4, e2e4, com.github.bhlangonijr.chesslib.Side.WHITE))

        val inferred = tracker.inferOpponentMoveByBoardState(board, stateAfterE4, emptyList(), true)
        assertEquals(e2e4, inferred)
    }

    @Test
    fun testPieceClassifierLoadsTemplatesAndRecognizesMessyFen() {
        val tplFile = java.io.File("src/main/assets/duolingo_templates.txt")
        assertTrue(tplFile.exists())
        val map = LinkedHashMap<Char, FloatArray>()
        tplFile.forEachLine { line ->
            val parts = line.split(":")
            if (parts.size == 2 && parts[0].length == 1) {
                map[parts[0][0]] = parts[1].split(",").map { it.toFloat() }.toFloatArray()
            }
        }
        assertEquals(12, map.size)

        val classifier = PieceClassifier(null)
        classifier.setTemplates(map)
        assertTrue(classifier.hasTemplates())
    }

    @Test
    fun resumesFromTheLastConfirmedPosition() {
        val board = Board().apply {
            doMove(Move(Square.E2, Square.E4))
            doMove(Move(Square.E7, Square.E5))
            doMove(Move(Square.G1, Square.F3))
        }
        val previous = tracker.boardToSquareStates(board)
        val fen = board.fen
        assertEquals(emptyList<Move>(), tracker.inferScreenMoves(board, previous, previous))

        val reply = Move(Square.B8, Square.C6)
        val next = board.clone().apply { doMove(reply) }
        assertEquals(listOf(reply), tracker.inferScreenMoves(board, tracker.boardToSquareStates(next), previous))
        assertEquals(fen, board.fen)
        assertNull(tracker.inferScreenMoves(board, tracker.boardToSquareStates(Board()), previous, allowReply = true))
    }

    @Test
    fun liftedPieceDoesNotCompleteTheMove() {
        val board = Board()
        val previous = tracker.boardToSquareStates(board)
        val move = Move(Square.E2, Square.E4)
        val inTransit = previous.copyOf()
        inTransit[Square.E2.ordinal] = BoardTracker.SquareState.EMPTY

        assertNull(tracker.inferScreenMoves(board, inTransit, previous, pendingMove = move, allowReply = true))
        assertNull(tracker.inferScreenMoves(board, inTransit, previous))

        val arrived = board.clone().apply { doMove(move) }
        assertEquals(listOf(move), tracker.inferScreenMoves(
            board, tracker.boardToSquareStates(arrived), previous, pendingMove = move
        ))
    }

    @Test
    fun castlingRequiresTheRookToFinishMoving() {
        val board = Board().apply { loadFromFen("r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 2 3") }
        val previous = tracker.boardToSquareStates(board)
        val castle = Move(Square.E1, Square.G1)
        val kingOnly = previous.copyOf()
        kingOnly[Square.E1.ordinal] = BoardTracker.SquareState.EMPTY
        kingOnly[Square.G1.ordinal] = BoardTracker.SquareState.WHITE_PIECE
        assertNull(tracker.inferScreenMoves(board, kingOnly, previous, pendingMove = castle))

        val arrived = board.clone().apply { doMove(castle) }
        assertEquals(listOf(castle), tracker.inferScreenMoves(
            board, tracker.boardToSquareStates(arrived), previous, pendingMove = castle
        ))
    }

    @Test
    fun confirmsPendingMoveAndFastReplyTogether() {
        val board = Board()
        val previous = tracker.boardToSquareStates(board)
        val first = Move(Square.E2, Square.E4)
        val reply = Move(Square.E7, Square.E5)
        val next = board.clone().apply {
            doMove(first)
            doMove(reply)
        }
        val observed = tracker.boardToSquareStates(next)
        assertEquals(listOf(first, reply), tracker.inferScreenMoves(
            board, observed, previous, pendingMove = first, allowReply = true
        ))
        assertEquals(listOf(first, reply), tracker.inferScreenMoves(board, observed, previous, allowReply = true))
    }
}
