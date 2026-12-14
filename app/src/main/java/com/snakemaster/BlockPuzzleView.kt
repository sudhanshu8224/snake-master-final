package com.snakemaster

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.random.Random

class BlockPuzzleView(
    context: Context,
    initialHighScore: Int = 0,
    private val onHighScoreChanged: (highScore: Int) -> Unit = {}
) : View(context) {
    private data class Cell(val x: Int, val y: Int)
    private data class Piece(val cells: List<Cell>, val color: Int)
    private data class BurstCell(val cell: Cell, val color: Int, val bornAt: Long)
    private data class ScorePopup(val text: String, val x: Float, val y: Float, val bornAt: Long)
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
    private val sound = GameSoundPlayer()
    private var soundEnabled = true
    private val burstCells = mutableListOf<BurstCell>()
    private val scorePopups = mutableListOf<ScorePopup>()
    private var playAgainBounds = RectF()
    private val animation = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { invalidate() }
    }

    init {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        newPieces()
        setBackgroundColor(COLOR_BACKGROUND)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animation.start()
    }

    override fun onDetachedFromWindow() {
        animation.cancel()
        sound.close()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isAttachedToWindow) animation.start()
        else animation.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = calculateLayout()
        canvas.drawColor(COLOR_BACKGROUND)
        drawScore(canvas)
        drawBoard(canvas, layout)
        drawRackLabel(canvas, layout)
        drawRack(canvas, layout)
        if (selectedPiece >= 0) drawPlacementPreview(canvas, layout)
        drawEffects(canvas, layout)
        if (gameOver) drawGameOver(canvas, layout)
    }

    private fun drawScore(canvas: Canvas) {
        val centerX = width / 2f
        val crown = Path().apply {
            moveTo(centerX - dp(62f), dp(29f))
            lineTo(centerX - dp(58f), dp(11f))
            lineTo(centerX - dp(47f), dp(21f))
            lineTo(centerX - dp(40f), dp(8f))
            lineTo(centerX - dp(33f), dp(21f))
            lineTo(centerX - dp(22f), dp(11f))
            lineTo(centerX - dp(18f), dp(29f))
            close()
        }
        paint.color = COLOR_GOLD
        canvas.drawPath(crown, paint)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = dp(17f)
        paint.typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
        canvas.drawText("SCORE  $score", centerX + dp(22f), dp(27f), paint)
        paint.color = COLOR_TEXT
        paint.textSize = dp(10f)
        canvas.drawText("BEST  $highScore", centerX, dp(45f), paint)
        paint.color = if (soundEnabled) COLOR_GOLD else COLOR_MUTED
        canvas.drawCircle(width - dp(30f), dp(25f), dp(17f), paint)
        paint.color = 0xff11224d.toInt()
        paint.textSize = dp(17f)
        canvas.drawText(if (soundEnabled) "♪" else "×", width - dp(30f), dp(31f), paint)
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
                val color = board[row * GRID_SIZE + column]
                if (color == EMPTY) {
                    paint.color = COLOR_EMPTY_CELL
                    canvas.drawRoundRect(
                        RectF(left, top, right, bottom),
                        layout.boardCell * .15f,
                        layout.boardCell * .15f,
                        paint
                    )
                } else {
                    drawGlossyBlock(
                        canvas,
                        RectF(left, top, right, bottom),
                        color,
                        1f
                    )
                }
            }
        }
        paint.color = COLOR_GOLD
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
            drawPiece(canvas, piece, originX, originY, layout.trayCell, piece.color, .9f)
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
            .46f
        )
    }

    private fun drawPiece(
        canvas: Canvas,
        piece: Piece,
        originX: Float,
        originY: Float,
        cellSize: Float,
        color: Int,
        alpha: Float
    ) {
        for (cell in piece.cells) {
            val inset = cellSize * .07f
            val rect = RectF(
                originX + cell.x * cellSize + inset,
                originY + cell.y * cellSize + inset,
                originX + (cell.x + 1) * cellSize - inset,
                originY + (cell.y + 1) * cellSize - inset
            )
            drawGlossyBlock(canvas, rect, color, alpha)
        }
    }

    private fun drawGlossyBlock(canvas: Canvas, rect: RectF, color: Int, alpha: Float) {
        val previousAlpha = paint.alpha
        paint.alpha = (255f * alpha).toInt().coerceIn(0, 255)
        paint.color = color
        paint.setShadowLayer(dp(2f), 0f, dp(2f), 0x8808132f.toInt())
        canvas.drawRoundRect(rect, rect.width() * .2f, rect.height() * .2f, paint)
        paint.clearShadowLayer()
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            lighten(color), color, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, rect.width() * .2f, rect.height() * .2f, paint)
        paint.shader = null
        paint.color = 0x88ffffff.toInt()
        canvas.drawRoundRect(
            RectF(rect.left + rect.width() * .14f, rect.top + rect.height() * .1f,
                rect.right - rect.width() * .14f, rect.top + rect.height() * .27f),
            rect.height() * .1f, rect.height() * .1f, paint
        )
        paint.color = 0x44000000
        canvas.drawRoundRect(
            RectF(rect.left + rect.width() * .12f, rect.bottom - rect.height() * .19f,
                rect.right - rect.width() * .12f, rect.bottom - rect.height() * .09f),
            rect.height() * .05f, rect.height() * .05f, paint
        )
        paint.alpha = previousAlpha
    }

    private fun lighten(color: Int): Int {
        val red = (((color shr 16) and 0xff) * 1.28f).toInt().coerceAtMost(255)
        val green = (((color shr 8) and 0xff) * 1.28f).toInt().coerceAtMost(255)
        val blue = ((color and 0xff) * 1.28f).toInt().coerceAtMost(255)
        return (color and -0x1000000) or (red shl 16) or (green shl 8) or blue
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
        paint.typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
        canvas.drawText("NO MOVES LEFT", width / 2f, layout.boardTop + layout.boardCell * 4.4f, paint)
        paint.textSize = dp(12f)
        canvas.drawText("SCORE  $score", width / 2f, layout.boardTop + layout.boardCell * 5.1f, paint)
        playAgainBounds.set(
            width / 2f - dp(78f),
            layout.boardTop + layout.boardCell * 5.55f,
            width / 2f + dp(78f),
            layout.boardTop + layout.boardCell * 6.55f
        )
        paint.shader = LinearGradient(
            playAgainBounds.left, playAgainBounds.top, playAgainBounds.right, playAgainBounds.bottom,
            0xffffe28b.toInt(), COLOR_GOLD, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(playAgainBounds, dp(14f), dp(14f), paint)
        paint.shader = null
        paint.color = 0xff11224d.toInt()
        paint.textSize = dp(13f)
        canvas.drawText("PLAY AGAIN", width / 2f, playAgainBounds.centerY() + dp(4f), paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawEffects(canvas: Canvas, layout: Layout) {
        val now = SystemClock.uptimeMillis()
        burstCells.removeAll { now - it.bornAt >= EFFECT_LIFETIME_MS }
        burstCells.forEach { burst ->
            val progress = (now - burst.bornAt).toFloat() / EFFECT_LIFETIME_MS
            val centerX = layout.boardLeft + (burst.cell.x + .5f) * layout.boardCell
            val centerY = layout.boardTop + (burst.cell.y + .5f) * layout.boardCell
            val radius = layout.boardCell * (.12f + progress * .65f)
            paint.color = burst.color
            paint.alpha = (220f * (1f - progress)).toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(1f, layout.boardCell * .08f * (1f - progress))
            canvas.drawCircle(centerX, centerY, radius, paint)
            paint.style = Paint.Style.FILL
            paint.alpha = 255
        }
        scorePopups.removeAll { now - it.bornAt >= POPUP_LIFETIME_MS }
        scorePopups.forEach { popup ->
            val progress = (now - popup.bornAt).toFloat() / POPUP_LIFETIME_MS
            paint.color = COLOR_GOLD
            paint.alpha = (255f * (1f - progress)).toInt()
            paint.textSize = dp(16f)
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
            canvas.drawText(
                popup.text,
                popup.x,
                popup.y - dp(36f) * progress,
                paint
            )
            paint.alpha = 255
            paint.textAlign = Paint.Align.LEFT
        }
    }

    private fun calculateLayout(): Layout {
        val padding = dp(12f)
        val boardTop = dp(60f)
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
                    if (playAgainBounds.contains(event.x, event.y)) {
                        resetGame()
                        performClick()
                    }
                    return true
                }
                if (event.y <= dp(48f) && event.x >= width - dp(60f)) {
                    soundEnabled = !soundEnabled
                    sound.enabled = soundEnabled
                    sound.play(520)
                    invalidate()
                    performClick()
                    return true
                }
                val layout = calculateLayout()
                selectedPiece = findPieceAt(event.x, event.y, layout)
                if (selectedPiece >= 0) {
                    sound.play(460)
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
                        if (canPlace(piece, column, row)) {
                            sound.play(640)
                            placePiece(selectedPiece, piece, column, row)
                        }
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
            val now = SystemClock.uptimeMillis()
            for (rowIndex in fullRows) {
                for (x in 0 until GRID_SIZE) burstCells += BurstCell(Cell(x, rowIndex), board[rowIndex * GRID_SIZE + x], now)
            }
            for (columnIndex in fullColumns) {
                for (y in 0 until GRID_SIZE) {
                    burstCells += BurstCell(Cell(columnIndex, y), board[y * GRID_SIZE + columnIndex], now)
                }
            }
            for (rowIndex in fullRows) {
                for (x in 0 until GRID_SIZE) board[rowIndex * GRID_SIZE + x] = EMPTY
            }
            for (columnIndex in fullColumns) {
                for (y in 0 until GRID_SIZE) board[y * GRID_SIZE + columnIndex] = EMPTY
            }
            comboStreak++
            val comboBonus = (clearedLines - 1) * MULTI_LINE_BONUS +
                (comboStreak - 1) * COMBO_BONUS
            val clearScore = clearedLines * POINTS_PER_LINE + comboBonus
            score += clearScore
            val comboText = when {
                comboStreak >= 4 -> "Combo 4+"
                comboStreak >= 2 -> "Combo $comboStreak"
                else -> "Good!"
            }
            scorePopups += ScorePopup("+$clearScore  $comboText", width / 2f, dp(54f), now)
            sound.play(660, 820 + comboStreak * 80, 980 + comboStreak * 100)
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
            sound.play(440, 350, 260, 180)
        }
    }

    private fun resetGame() {
        board.fill(EMPTY)
        burstCells.clear()
        scorePopups.clear()
        score = 0
        comboStreak = 0
        gameOver = false
        gameOverAnnounced = false
        selectedPiece = -1
        newPieces()
        invalidate()
    }

    fun release() {
        animation.cancel()
        sound.close()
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
        private const val EFFECT_LIFETIME_MS = 620L
        private const val POPUP_LIFETIME_MS = 1_000L
        private const val COLOR_BACKGROUND = 0xff1b3678.toInt()
        private const val COLOR_GOLD = 0xffffce54.toInt()
        private const val COLOR_TEXT = 0xfffff5dc.toInt()
        private const val COLOR_MUTED = 0xff9baac5.toInt()
        private const val COLOR_EMPTY_CELL = 0xff11224d.toInt()
        private const val COLOR_BOARD_BORDER = 0xff405d9b.toInt()
        private const val COLOR_PREVIEW_VALID = 0x997bffcf.toInt()
        private const val COLOR_PREVIEW_INVALID = 0x99ff647a.toInt()
        private const val COLOR_OVERLAY = 0xdd091337.toInt()

        private val PIECE_COLORS = intArrayOf(
            0xffffc83d.toInt(),
            0xfff04f55.toInt(),
            0xff44d17a.toInt(),
            0xff398bff.toInt(),
            0xffa565ed.toInt(),
            0xffff913d.toInt(),
            0xff32d8dc.toInt()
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
