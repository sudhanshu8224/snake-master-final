package com.snakemaster

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.random.Random

class BlockPuzzleView(
    context: Context,
    initialHighScore: Int = 0,
    private val onHighScoreChanged: (highScore: Int) -> Unit = {}
) : View(context) {
    private data class Cell(val x: Int, val y: Int)
    private data class Piece(val cells: List<Cell>, val color: Int)
    private data class Layout(
        val padding: Float,
        val boardLeft: Float,
        val boardTop: Float,
        val boardCell: Float,
        val trayLabelY: Float,
        val trayTop: Float,
        val trayCell: Float,
        val traySlotWidth: Float,
        val trayBottom: Float
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val board = IntArray(GRID_SIZE * GRID_SIZE)
    private val pieces = arrayOfNulls<Piece>(PIECES_PER_SET)
    private var score = 0
    private var highScore = initialHighScore.coerceAtLeast(0)
    private var comboStreak = 0
    private var gameOver = false
    private var gameOverAnnounced = false
    private var selectedPiece = -1
    private var grabbedCell = Cell(0, 0)
    private var dragX = 0f
    private var dragY = 0f
    private var textToSpeech: TextToSpeech? = null
    private var speechReady = false
    private var toneGenerator: ToneGenerator? = null

    init {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        newPieces()
        textToSpeech = TextToSpeech(context.applicationContext) { status ->
            speechReady = status == TextToSpeech.SUCCESS
            if (speechReady) textToSpeech?.language = Locale.getDefault()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = calculateLayout()
        drawScore(canvas)
        drawBoard(canvas, layout)
        drawRackLabel(canvas, layout)
        drawRack(canvas, layout)
        if (selectedPiece >= 0) drawPlacementPreview(canvas, layout)
        if (gameOver) drawGameOver(canvas, layout)
    }

    private fun drawScore(canvas: Canvas) {
        paint.color = COLOR_TEXT
        paint.textSize = dp(15f)
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText("SCORE  $score", dp(14f), dp(29f), paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("BEST  $highScore", width - dp(14f), dp(29f), paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawBoard(canvas: Canvas, layout: Layout) {
        val gap = layout.boardCell * .075f
        for (row in 0 until GRID_SIZE) {
            for (column in 0 until GRID_SIZE) {
                val left = layout.boardLeft + column * layout.boardCell + gap
                val top = layout.boardTop + row * layout.boardCell + gap
                val right = layout.boardLeft + (column + 1) * layout.boardCell - gap
                val bottom = layout.boardTop + (row + 1) * layout.boardCell - gap
                paint.color = board[row * GRID_SIZE + column].takeIf { it != EMPTY }
                    ?: COLOR_EMPTY_CELL
                canvas.drawRoundRect(
                    RectF(left, top, right, bottom),
                    layout.boardCell * .15f,
                    layout.boardCell * .15f,
                    paint
                )
            }
        }
        paint.color = COLOR_BOARD_BORDER
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1f)
        canvas.drawRoundRect(
            RectF(
                layout.boardLeft,
                layout.boardTop,
                layout.boardLeft + layout.boardCell * GRID_SIZE,
                layout.boardTop + layout.boardCell * GRID_SIZE
            ),
            dp(8f),
            dp(8f),
            paint
        )
        paint.style = Paint.Style.FILL
    }

    private fun drawRackLabel(canvas: Canvas, layout: Layout) {
        paint.color = COLOR_MUTED
        paint.textSize = dp(11f)
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("DRAG A PIECE TO THE BOARD", width / 2f, layout.trayLabelY, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawRack(canvas: Canvas, layout: Layout) {
        for (index in pieces.indices) {
            val piece = pieces[index] ?: continue
            if (index == selectedPiece) continue
            val bounds = shapeBounds(piece)
            val originX = layout.padding + layout.traySlotWidth * index +
                (layout.traySlotWidth - bounds.first * layout.trayCell) / 2f
            val originY = layout.trayTop +
                (layout.trayBottom - layout.trayTop - bounds.second * layout.trayCell) / 2f
            drawPiece(canvas, piece, originX, originY, layout.trayCell, piece.color, .12f)
        }
    }

    private fun drawPlacementPreview(canvas: Canvas, layout: Layout) {
        val piece = pieces.getOrNull(selectedPiece) ?: return
        val firstColumn = ((dragX - layout.boardLeft) / layout.boardCell).toInt() - grabbedCell.x
        val firstRow = ((dragY - layout.boardTop) / layout.boardCell).toInt() - grabbedCell.y
        val valid = canPlace(piece, firstColumn, firstRow)
        val tint = if (valid) COLOR_PREVIEW_VALID else COLOR_PREVIEW_INVALID
        drawPiece(
            canvas,
            piece,
            layout.boardLeft + firstColumn * layout.boardCell,
            layout.boardTop + firstRow * layout.boardCell,
            layout.boardCell,
            tint,
            .08f
        )
    }

    private fun drawPiece(
        canvas: Canvas,
        piece: Piece,
        originX: Float,
        originY: Float,
        cellSize: Float,
        color: Int,
        insetRatio: Float
    ) {
        val inset = cellSize * insetRatio
        paint.color = color
        for (cell in piece.cells) {
            val left = originX + cell.x * cellSize + inset
            val top = originY + cell.y * cellSize + inset
            canvas.drawRoundRect(
                RectF(left, top, left + cellSize - inset * 2f, top + cellSize - inset * 2f),
                cellSize * .17f,
                cellSize * .17f,
                paint
            )
        }
    }

    private fun drawGameOver(canvas: Canvas, layout: Layout) {
        paint.color = COLOR_OVERLAY
        canvas.drawRoundRect(
            RectF(
                layout.boardLeft,
                layout.boardTop,
                layout.boardLeft + layout.boardCell * GRID_SIZE,
                layout.boardTop + layout.boardCell * GRID_SIZE
            ),
            dp(8f),
            dp(8f),
            paint
        )
        paint.color = COLOR_TEXT
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = dp(22f)
        canvas.drawText("NO MOVES LEFT", width / 2f, layout.boardTop + layout.boardCell * 4.7f, paint)
        paint.textSize = dp(14f)
        canvas.drawText("Tap to play again", width / 2f, layout.boardTop + layout.boardCell * 5.4f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun calculateLayout(): Layout {
        val padding = dp(12f)
        val boardTop = dp(54f)
        val boardSize = minOf(
            width - padding * 2f,
            (height - boardTop) * .54f
        ).coerceAtLeast(0f)
        val boardCell = boardSize / GRID_SIZE
        val boardLeft = (width - boardSize) / 2f
        val trayLabelY = boardTop + boardSize + dp(23f)
        val trayTop = trayLabelY + dp(12f)
        val trayBottom = height - padding
        val traySlotWidth = (width - padding * 2f) / PIECES_PER_SET
        val trayCell = minOf(
            boardCell * .62f,
            traySlotWidth / 4.2f,
            (trayBottom - trayTop) / 4f
        ).coerceAtLeast(dp(7f))
        return Layout(
            padding,
            boardLeft,
            boardTop,
            boardCell,
            trayLabelY,
            trayTop,
            trayCell,
            traySlotWidth,
            trayBottom
        )
    }

    private fun shapeBounds(piece: Piece): Pair<Int, Int> =
        (piece.cells.maxOf { it.x } + 1) to (piece.cells.maxOf { it.y } + 1)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (gameOver) {
                    resetGame()
                    performClick()
                    return true
                }
                val layout = calculateLayout()
                selectedPiece = findPieceAt(event.x, event.y, layout)
                if (selectedPiece >= 0) {
                    val piece = pieces[selectedPiece] ?: return true
                    grabbedCell = nearestShapeCell(piece, event.x, event.y, selectedPiece, layout)
                    dragX = event.x
                    dragY = event.y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (selectedPiece >= 0) {
                    dragX = event.x
                    dragY = event.y
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (selectedPiece >= 0) {
                    val layout = calculateLayout()
                    val piece = pieces[selectedPiece]
                    if (piece != null) {
                        val column = ((event.x - layout.boardLeft) / layout.boardCell).toInt() - grabbedCell.x
                        val row = ((event.y - layout.boardTop) / layout.boardCell).toInt() - grabbedCell.y
                        if (canPlace(piece, column, row)) placePiece(selectedPiece, piece, column, row)
                    }
                    selectedPiece = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                }
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                selectedPiece = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun findPieceAt(x: Float, y: Float, layout: Layout): Int {
        if (y < layout.trayTop || y > layout.trayBottom) return -1
        val slot = ((x - layout.padding) / layout.traySlotWidth).toInt()
        return slot.takeIf { it in pieces.indices && pieces[it] != null } ?: -1
    }

    private fun nearestShapeCell(
        piece: Piece,
        touchX: Float,
        touchY: Float,
        pieceIndex: Int,
        layout: Layout
    ): Cell {
        val bounds = shapeBounds(piece)
        val originX = layout.padding + layout.traySlotWidth * pieceIndex +
            (layout.traySlotWidth - bounds.first * layout.trayCell) / 2f
        val originY = layout.trayTop +
            (layout.trayBottom - layout.trayTop - bounds.second * layout.trayCell) / 2f
        return piece.cells.minBy { cell ->
            val centerX = originX + (cell.x + .5f) * layout.trayCell
            val centerY = originY + (cell.y + .5f) * layout.trayCell
            val dx = touchX - centerX
            val dy = touchY - centerY
            dx * dx + dy * dy
        }
    }

    private fun canPlace(piece: Piece, column: Int, row: Int): Boolean =
        piece.cells.all { cell ->
            val x = column + cell.x
            val y = row + cell.y
            x in 0 until GRID_SIZE && y in 0 until GRID_SIZE &&
                board[y * GRID_SIZE + x] == EMPTY
        }

    private fun placePiece(pieceIndex: Int, piece: Piece, column: Int, row: Int) {
        piece.cells.forEach { cell ->
            board[(row + cell.y) * GRID_SIZE + column + cell.x] = piece.color
        }
        pieces[pieceIndex] = null

        val fullRows = (0 until GRID_SIZE).filter { y ->
            (0 until GRID_SIZE).all { x -> board[y * GRID_SIZE + x] != EMPTY }
        }
        val fullColumns = (0 until GRID_SIZE).filter { x ->
            (0 until GRID_SIZE).all { y -> board[y * GRID_SIZE + x] != EMPTY }
        }
        val clearedLines = fullRows.size + fullColumns.size
        if (clearedLines > 0) {
            for (rowIndex in fullRows) {
                for (x in 0 until GRID_SIZE) board[rowIndex * GRID_SIZE + x] = EMPTY
            }
            for (columnIndex in fullColumns) {
                for (y in 0 until GRID_SIZE) board[y * GRID_SIZE + columnIndex] = EMPTY
            }
            comboStreak++
            val comboBonus = (clearedLines - 1) * MULTI_LINE_BONUS +
                (comboStreak - 1) * COMBO_BONUS
            score += clearedLines * POINTS_PER_LINE + comboBonus
            announceClear(clearedLines)
        } else {
            comboStreak = 0
        }
        score += piece.cells.size * POINTS_PER_BLOCK
        if (score > highScore) {
            highScore = score
            onHighScoreChanged(highScore)
        }

        if (pieces.all { it == null }) newPieces()
        if (!hasAnyMove()) finishGame()
        invalidate()
    }

    private fun hasAnyMove(): Boolean {
        for (piece in pieces.filterNotNull()) {
            for (row in 0 until GRID_SIZE) {
                for (column in 0 until GRID_SIZE) {
                    if (canPlace(piece, column, row)) return true
                }
            }
        }
        return false
    }

    private fun newPieces() {
        repeat(PIECES_PER_SET) { index ->
            pieces[index] = Piece(
                SHAPES.random().map { Cell(it.x, it.y) },
                PIECE_COLORS.random()
            )
        }
    }

    private fun finishGame() {
        gameOver = true
        if (!gameOverAnnounced) {
            gameOverAnnounced = true
            announce("Bad")
        }
    }

    private fun resetGame() {
        board.fill(EMPTY)
        score = 0
        comboStreak = 0
        gameOver = false
        gameOverAnnounced = false
        selectedPiece = -1
        newPieces()
        invalidate()
    }

    private fun announceClear(lines: Int) {
        val word = when {
            lines >= 3 -> "Excellent"
            lines == 2 -> "Better"
            else -> "Good"
        }
        announce(word)
    }

    private fun announce(word: String) {
        val engine = textToSpeech
        if (speechReady && engine != null &&
            engine.speak(word, TextToSpeech.QUEUE_FLUSH, null, "block-puzzle-$word") != TextToSpeech.ERROR) {
            return
        }
        playFallbackTone()
    }

    private fun playFallbackTone() {
        try {
            val generator = toneGenerator ?: ToneGenerator(
                AudioManager.STREAM_MUSIC,
                ToneGenerator.MAX_VOLUME
            ).also { toneGenerator = it }
            generator.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
        } catch (_: RuntimeException) {
            // Audio may be unavailable on some devices; gameplay remains unaffected.
        }
    }

    fun release() {
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        toneGenerator?.release()
        toneGenerator = null
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    companion object {
        private const val GRID_SIZE = 10
        private const val PIECES_PER_SET = 3
        private const val EMPTY = 0
        private const val POINTS_PER_BLOCK = 5
        private const val POINTS_PER_LINE = 100
        private const val MULTI_LINE_BONUS = 100
        private const val COMBO_BONUS = 50
        private const val COLOR_TEXT = 0xffe6edf7.toInt()
        private const val COLOR_MUTED = 0xff9baac5.toInt()
        private const val COLOR_EMPTY_CELL = 0xff1a253b.toInt()
        private const val COLOR_BOARD_BORDER = 0xff35435f.toInt()
        private const val COLOR_PREVIEW_VALID = 0xff70d6b7.toInt()
        private const val COLOR_PREVIEW_INVALID = 0xffec6b75.toInt()
        private const val COLOR_OVERLAY = 0xdd10172a.toInt()

        private val PIECE_COLORS = intArrayOf(
            0xff70d6b7.toInt(),
            0xff5da9e9.toInt(),
            0xffe8b45b.toInt(),
            0xffc58be2.toInt(),
            0xffec6b75.toInt(),
            0xff5bd1c5.toInt()
        )

        private val SHAPES = listOf(
            listOf(Cell(0, 0)),
            listOf(Cell(0, 0), Cell(1, 0)),
            listOf(Cell(0, 0), Cell(1, 0), Cell(2, 0)),
            listOf(Cell(0, 0), Cell(0, 1), Cell(1, 1)),
            listOf(Cell(0, 0), Cell(1, 0), Cell(0, 1), Cell(1, 1)),
            listOf(Cell(0, 0), Cell(1, 0), Cell(2, 0), Cell(3, 0)),
            listOf(Cell(0, 0), Cell(0, 1), Cell(0, 2), Cell(1, 2)),
            listOf(Cell(0, 0), Cell(1, 0), Cell(2, 0), Cell(1, 1)),
            listOf(Cell(1, 0), Cell(2, 0), Cell(0, 1), Cell(1, 1)),
            listOf(Cell(0, 0), Cell(0, 1), Cell(1, 1), Cell(1, 2))
        )
    }
}
