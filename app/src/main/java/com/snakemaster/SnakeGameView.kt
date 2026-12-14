package com.snakemaster

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.random.Random

class SnakeGameView(
    context: Context,
    initialHighScore: Int = 0,
    initialSpeedMs: Long = DEFAULT_SPEED_MS,
    private val onStatsChanged: (score: Int, highScore: Int) -> Unit = { _, _ -> }
) : View(context) {
    private data class Cell(val x: Int, val y: Int)
    private data class Particle(val x: Float, val y: Float, val color: Int, val bornAt: Long)
    private data class ScorePopup(val x: Float, val y: Float, val text: String, val bornAt: Long)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())
    private val sound = GameSoundPlayer()
    private val columns = 20
    private val rows = 22
    private val snake = mutableListOf(Cell(8, 10), Cell(7, 10), Cell(6, 10))
    private var previousSnake = snake.toList()
    private var direction = Cell(1, 0)
    private var nextDirection = direction
    private var food = Cell(14, 10)
    private var bonusFood = false
    private var score = 0
    private var highScore = initialHighScore.coerceAtLeast(0)
    var speedMs: Long = initialSpeedMs.coerceIn(MIN_SPEED_MS, MAX_SPEED_MS)
        private set
    private var gameOver = false
    private var running = false
    private var moveStartedAt = SystemClock.uptimeMillis()
    private var touchDownX = 0f
    private var touchDownY = 0f
    private val particles = mutableListOf<Particle>()
    private val scorePopups = mutableListOf<ScorePopup>()
    private var playAgainBounds = RectF()
    private val animation = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { invalidate() }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!gameOver) advance()
            invalidate()
            if (running) handler.postDelayed(this, speedMs)
        }
    }

    init {
        setBackgroundColor(0xff071b18.toInt())
        isClickable = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animation.start()
    }

    override fun onDetachedFromWindow() {
        animation.cancel()
        stop()
        sound.close()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isAttachedToWindow) animation.start()
        else animation.cancel()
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
        if (x != -nextDirection.x || y != -nextDirection.y) {
            if (x != nextDirection.x || y != nextDirection.y) sound.play(520)
            nextDirection = Cell(x, y)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cell = minOf(width.toFloat() / columns, height.toFloat() / rows)
        val left = (width - cell * columns) / 2f
        val top = (height - cell * rows) / 2f
        drawArena(canvas, left, top, cell)
        drawFood(canvas, left, top, cell)
        drawSnake(canvas, left, top, cell)
        drawEffects(canvas, left, top, cell)
        if (gameOver) {
            paint.color = 0xd9071719.toInt()
            canvas.drawRect(left, top, left + cell * columns, top + cell * rows, paint)
            paint.color = Color.WHITE
            paint.textSize = cell * .9f
            paint.typeface = android.graphics.Typeface.create("sans-serif-rounded", android.graphics.Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("GAME OVER", width / 2f, height / 2f - cell * .35f, paint)
            paint.textSize = cell * .42f
            canvas.drawText("BEST  $highScore", width / 2f, height / 2f + cell * .35f, paint)
            playAgainBounds.set(
                width / 2f - cell * 3.2f,
                height / 2f + cell * .7f,
                width / 2f + cell * 3.2f,
                height / 2f + cell * 2f
            )
            paint.shader = LinearGradient(
                playAgainBounds.left, playAgainBounds.top, playAgainBounds.right, playAgainBounds.bottom,
                0xffb5ffbd.toInt(), 0xff42d392.toInt(), android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(playAgainBounds, cell * .3f, cell * .3f, paint)
            paint.shader = null
            paint.color = 0xff0a3b2d.toInt()
            paint.textSize = cell * .4f
            canvas.drawText("PLAY AGAIN", width / 2f, playAgainBounds.centerY() + cell * .14f, paint)
            paint.textAlign = Paint.Align.LEFT
        }
    }

    private fun drawArena(canvas: Canvas, left: Float, top: Float, cell: Float) {
        val arena = RectF(left, top, left + cell * columns, top + cell * rows)
        paint.shader = LinearGradient(
            left, top, left + cell * columns, top + cell * rows,
            0xff163d32.toInt(), 0xff0a241f.toInt(), android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(arena, cell * .45f, cell * .45f, paint)
        paint.shader = null
        paint.color = 0x227bd59b
        paint.strokeWidth = maxOf(1f, cell * .025f)
        for (x in 0..columns) {
            val lineX = left + x * cell
            canvas.drawLine(lineX, top, lineX, top + rows * cell, paint)
        }
        for (y in 0..rows) {
            val lineY = top + y * cell
            canvas.drawLine(left, lineY, left + columns * cell, lineY, paint)
        }
    }

    private fun drawFood(canvas: Canvas, left: Float, top: Float, cell: Float) {
        val centerX = left + (food.x + .5f) * cell
        val centerY = top + (food.y + .5f) * cell
        val pulse = .9f + .12f * kotlin.math.sin(SystemClock.uptimeMillis() / 170.0).toFloat()
        paint.color = if (bonusFood) 0x55ffd45e else 0x55ff5364
        canvas.drawCircle(centerX, centerY, cell * .57f * pulse, paint)
        paint.shader = LinearGradient(
            centerX, centerY - cell * .38f, centerX, centerY + cell * .36f,
            if (bonusFood) 0xffffef87.toInt() else 0xffff7481.toInt(),
            if (bonusFood) 0xffed9b24.toInt() else 0xffd9234c.toInt(),
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawCircle(centerX, centerY, cell * .34f * pulse, paint)
        paint.shader = null
        paint.color = 0xff4b9b48.toInt()
        canvas.drawOval(
            RectF(centerX, centerY - cell * .46f, centerX + cell * .24f, centerY - cell * .23f),
            paint
        )
        paint.color = 0xccffffff.toInt()
        canvas.drawCircle(centerX - cell * .12f, centerY - cell * .12f, cell * .055f, paint)
    }

    private fun drawSnake(canvas: Canvas, left: Float, top: Float, cell: Float) {
        val progress = ((SystemClock.uptimeMillis() - moveStartedAt).toFloat() / speedMs)
            .coerceIn(0f, 1f)
        val points = snake.mapIndexed { index, part ->
            val from = if (index == 0) previousSnake.firstOrNull() ?: part
                else previousSnake.getOrNull(index - 1) ?: part
            val x = from.x + (part.x - from.x) * progress
            val y = from.y + (part.y - from.y) * progress
            (left + (x + .5f) * cell) to (top + (y + .5f) * cell)
        }
        for (index in 1 until points.size) {
            val previous = points[index - 1]
            val current = points[index]
            paint.color = 0xff27aa72.toInt()
            paint.strokeWidth = cell * .58f
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(previous.first, previous.second, current.first, current.second, paint)
        }
        points.forEachIndexed { index, point ->
            val radius = cell * (.42f - .12f * index / maxOf(1, points.lastIndex))
            val bounds = RectF(point.first - radius, point.second - radius, point.first + radius, point.second + radius)
            paint.shader = LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                if (index == 0) 0xffb3ffe2.toInt() else 0xff61e7a5.toInt(),
                if (index == 0) 0xff26bd91.toInt() else 0xff16875c.toInt(),
                android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(bounds, radius * .72f, radius * .72f, paint)
            paint.shader = null
            paint.color = 0x77ffffff
            canvas.drawRoundRect(
                RectF(bounds.left + radius * .2f, bounds.top + radius * .13f, bounds.right - radius * .2f, bounds.top + radius * .32f),
                radius, radius, paint
            )
        }
        val head = points.firstOrNull() ?: return
        val forwardX = direction.x.toFloat()
        val forwardY = direction.y.toFloat()
        val sideX = -forwardY
        val sideY = forwardX
        val blink = SystemClock.uptimeMillis() % 3_700L < 130L
        for (side in intArrayOf(-1, 1)) {
            val eyeX = head.first + forwardX * cell * .1f + sideX * cell * .18f * side
            val eyeY = head.second + forwardY * cell * .1f + sideY * cell * .18f * side
            paint.color = if (blink) 0xff145b49.toInt() else Color.WHITE
            canvas.drawOval(
                RectF(eyeX - cell * .085f, eyeY - cell * .11f, eyeX + cell * .085f, eyeY + cell * .11f),
                paint
            )
            if (!blink) {
                paint.color = 0xff123c38.toInt()
                canvas.drawCircle(eyeX + forwardX * cell * .025f, eyeY + forwardY * cell * .03f, cell * .045f, paint)
            }
        }
        val tongueWag = kotlin.math.sin(SystemClock.uptimeMillis() / 75.0).toFloat() * cell * .07f
        val tongueStartX = head.first + forwardX * cell * .28f
        val tongueStartY = head.second + forwardY * cell * .28f
        val tongueEndX = head.first + forwardX * cell * .57f + sideX * tongueWag
        val tongueEndY = head.second + forwardY * cell * .57f + sideY * tongueWag
        paint.color = 0xffff6477.toInt()
        paint.strokeWidth = maxOf(1f, cell * .055f)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(tongueStartX, tongueStartY, tongueEndX, tongueEndY, paint)
        canvas.drawLine(tongueEndX, tongueEndY, tongueEndX + sideX * cell * .13f, tongueEndY + sideY * cell * .13f, paint)
    }

    private fun drawEffects(canvas: Canvas, left: Float, top: Float, cell: Float) {
        val now = SystemClock.uptimeMillis()
        particles.removeAll { now - it.bornAt >= PARTICLE_LIFETIME_MS }
        particles.forEach { particle ->
            val progress = (now - particle.bornAt).toFloat() / PARTICLE_LIFETIME_MS
            paint.color = particle.color
            paint.alpha = (255f * (1f - progress)).toInt()
            val offset = (progress - .5f) * cell * 1.5f
            canvas.drawCircle(left + particle.x * cell, top + particle.y * cell - offset, cell * .07f * (1f - progress), paint)
        }
        scorePopups.removeAll { now - it.bornAt >= POPUP_LIFETIME_MS }
        scorePopups.forEach { popup ->
            val progress = (now - popup.bornAt).toFloat() / POPUP_LIFETIME_MS
            paint.color = Color.WHITE
            paint.alpha = (255f * (1f - progress)).toInt()
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = cell * .55f
            paint.typeface = android.graphics.Typeface.create("sans-serif-rounded", android.graphics.Typeface.BOLD)
            canvas.drawText(popup.text, left + popup.x * cell, top + popup.y * cell - progress * cell * 1.3f, paint)
            paint.alpha = 255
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
            sound.play(440, 330, 220)
            return
        }
        previousSnake = snake.toList()
        snake.add(0, next)
        moveStartedAt = SystemClock.uptimeMillis()
        if (next == food) {
            val earned = if (bonusFood) BONUS_FOOD_POINTS else FOOD_POINTS
            score += earned
            if (score > highScore) highScore = score
            onStatsChanged(score, highScore)
            sound.play(if (bonusFood) 880 else 720, if (bonusFood) 1_120 else 960)
            repeat(14) {
                particles += Particle(
                    food.x + .5f + Random.nextFloat() * .6f - .3f,
                    food.y + .5f + Random.nextFloat() * .6f - .3f,
                    if (bonusFood) 0xffffd66b.toInt() else 0xffff6477.toInt(),
                    SystemClock.uptimeMillis()
                )
            }
            scorePopups += ScorePopup(food.x + .5f, food.y + .25f, "+$earned", SystemClock.uptimeMillis())
            placeFood()
        } else {
            snake.removeAt(snake.lastIndex)
        }
    }

    private fun placeFood() {
        val free = (0 until columns).flatMap { x -> (0 until rows).map { y -> Cell(x, y) } }
            .filterNot { snake.contains(it) }
        if (free.isEmpty()) gameOver = true else {
            food = free.random()
            bonusFood = Random.nextInt(BONUS_FOOD_CHANCE) == 0
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (gameOver) {
                    if (playAgainBounds.contains(event.x, event.y)) reset()
                    performClick()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) >= SWIPE_THRESHOLD_PX) {
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        changeDirection(if (dx > 0) 1 else -1, 0)
                    } else {
                        changeDirection(0, if (dy > 0) 1 else -1)
                    }
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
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
        bonusFood = false
        previousSnake = snake.toList()
        particles.clear()
        scorePopups.clear()
        moveStartedAt = SystemClock.uptimeMillis()
        score = 0
        gameOver = false
        onStatsChanged(score, highScore)
        invalidate()
    }

    companion object {
        private const val FOOD_POINTS = 10
        private const val BONUS_FOOD_POINTS = 50
        private const val BONUS_FOOD_CHANCE = 7
        private const val PARTICLE_LIFETIME_MS = 650L
        private const val POPUP_LIFETIME_MS = 900L
        private const val SWIPE_THRESHOLD_PX = 28f
        private const val MIN_SPEED_MS = 80L
        private const val MAX_SPEED_MS = 300L
        private const val DEFAULT_SPEED_MS = 180L
    }
}
