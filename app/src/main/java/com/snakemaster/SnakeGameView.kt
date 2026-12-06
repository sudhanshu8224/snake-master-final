package com.snakemaster

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.os.Handler
import android.os.Looper
import kotlin.random.Random

class SnakeGameView(
    context: Context,
    initialHighScore: Int = 0,
    initialSpeedMs: Long = DEFAULT_SPEED_MS,
    private val onStatsChanged: (score: Int, highScore: Int) -> Unit = { _, _ -> }
) : View(context) {
    private data class Cell(val x: Int, val y: Int)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())
    private val columns = 20
    private val rows = 22
    private val snake = mutableListOf(Cell(8, 10), Cell(7, 10), Cell(6, 10))
    private var direction = Cell(1, 0)
    private var nextDirection = direction
    private var food = Cell(14, 10)
    private var score = 0
    private var highScore = initialHighScore.coerceAtLeast(0)
    var speedMs: Long = initialSpeedMs.coerceIn(MIN_SPEED_MS, MAX_SPEED_MS)
        private set
    private var gameOver = false
    private var running = false
    private val tick = object : Runnable {
        override fun run() {
            if (!gameOver) advance()
            invalidate()
            if (running) handler.postDelayed(this, speedMs)
        }
    }

    init {
        setBackgroundColor(0xff121c2c.toInt())
    }

    fun start() {
        if (running) return
        running = true
        handler.postDelayed(tick, speedMs)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    fun setSpeed(speedMs: Long) {
        this.speedMs = speedMs.coerceIn(MIN_SPEED_MS, MAX_SPEED_MS)
        if (running) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, this.speedMs)
        }
    }

    fun changeDirection(x: Int, y: Int) {
        if (x != 0 && y != 0) return
        if (x !in -1..1 || y !in -1..1 || (x == 0 && y == 0)) return
        if (x != -nextDirection.x || y != -nextDirection.y) nextDirection = Cell(x, y)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cell = minOf(width.toFloat() / columns, height.toFloat() / rows)
        val left = (width - cell * columns) / 2f
        val top = (height - cell * rows) / 2f
        paint.color = 0xffec6b75.toInt()
        canvas.drawCircle(left + (food.x + .5f) * cell, top + (food.y + .5f) * cell, cell * .34f, paint)
        snake.forEachIndexed { index, part ->
            paint.color = if (index == 0) 0xff70d6b7.toInt() else 0xff32a982.toInt()
            val inset = cell * .07f
            canvas.drawRoundRect(
                RectF(left + part.x * cell + inset, top + part.y * cell + inset,
                    left + (part.x + 1) * cell - inset, top + (part.y + 1) * cell - inset),
                cell * .2f, cell * .2f, paint
            )
        }
        if (gameOver) {
            paint.color = 0xdd10172a.toInt()
            canvas.drawRect(left, top, left + cell * columns, top + cell * rows, paint)
            paint.color = 0xffffffff.toInt()
            paint.textSize = cell * .95f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("Game over", width / 2f, height / 2f, paint)
            paint.textSize = cell * .48f
            canvas.drawText("Tap to play again", width / 2f, height / 2f + cell, paint)
            paint.textAlign = Paint.Align.LEFT
        }
    }

    private fun advance() {
        direction = nextDirection
        val head = snake.first()
        val next = Cell(head.x + direction.x, head.y + direction.y)
        if (next.x !in 0 until columns || next.y !in 0 until rows ||
            snake.dropLast(1).contains(next)) {
            gameOver = true
            return
        }
        snake.add(0, next)
        if (next == food) {
            score += 1
            if (score > highScore) highScore = score
            onStatsChanged(score, highScore)
            placeFood()
        } else {
            snake.removeAt(snake.lastIndex)
        }
    }

    private fun placeFood() {
        val free = (0 until columns).flatMap { x -> (0 until rows).map { y -> Cell(x, y) } }
            .filterNot { snake.contains(it) }
        if (free.isEmpty()) gameOver = true else food = free.random()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                if (gameOver) {
                    reset()
                    performClick()
                }
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun reset() {
        snake.clear()
        snake.addAll(listOf(Cell(8, 10), Cell(7, 10), Cell(6, 10)))
        direction = Cell(1, 0)
        nextDirection = direction
        food = Cell(Random.nextInt(columns), Random.nextInt(rows))
        score = 0
        gameOver = false
        onStatsChanged(score, highScore)
        invalidate()
    }

    companion object {
        private const val MIN_SPEED_MS = 80L
        private const val MAX_SPEED_MS = 300L
        private const val DEFAULT_SPEED_MS = 180L
    }
}
