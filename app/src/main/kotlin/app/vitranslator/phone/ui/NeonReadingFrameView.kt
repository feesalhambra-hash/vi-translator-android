package app.vitranslator.phone.ui

import android.annotation.SuppressLint
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** A single draggable OCR reading frame, rendered in cyan neon over the game picture. */
@SuppressLint("ViewConstructor")
class NeonReadingFrameView(private val k: Kit) : View(k.ctx) {
    companion object {
        const val NEON = 0xFF00E5FF.toInt()
        private const val HANDLE_MIN = 0.08f
    }

    var frameX = 0.05f
    var frameY = 0.58f
    var w = 0.90f
    var h = 0.32f

    var changed: ((frameX: Float, frameY: Float, w: Float, h: Float) -> Unit)? = null

    private val frame = RectF()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = k.dp(3).toFloat()
        color = NEON
        maskFilter = BlurMaskFilter(k.dp(5).toFloat(), BlurMaskFilter.Blur.NORMAL)
        alpha = 70
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = k.dp(1.5f).toFloat()
        color = NEON
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = NEON
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = k.dp(1.5f).toFloat()
        color = NEON
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val specW = MeasureSpec.getSize(widthMeasureSpec)
        val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec)
        val hPx = if (specW * 9 / 16 > room) room else specW * 9 / 16
        setMeasuredDimension(if (specW * 9 / 16 > room) room * 16 / 9 else specW, hPx)
    }

    override fun onDraw(c: Canvas) {
        frame.set(frameX * width, frameY * height, (frameX + w) * width, (frameY + h) * height)
        c.drawRect(frame, glow)
        c.drawRect(frame, border)

        val handleW = k.dp(48).toFloat()
        val handleH = k.dp(5).toFloat()
        c.drawRoundRect(frame.centerX() - handleW / 2, frame.top - handleH / 2,
            frame.centerX() + handleW / 2, frame.top + handleH / 2, handleH / 2, handleH / 2, handle)
        c.drawRoundRect(frame.centerX() - handleW / 2, frame.bottom - handleH / 2,
            frame.centerX() + handleW / 2, frame.bottom + handleH / 2, handleH / 2, handleH / 2, handle)

        val size = k.dp(24).toFloat()
        val cx = frame.right - k.dp(20).toFloat()
        val cy = frame.bottom - k.dp(20).toFloat()
        c.drawRoundRect(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2, k.dp(6).toFloat(), k.dp(6).toFloat(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = 0xCC070A0F.toInt()
            })
        val inset = k.dp(7).toFloat()
        c.drawLine(cx - inset, cy + inset, cx + inset, cy - inset, iconPaint)
        c.drawLine(cx - inset, cy + inset, cx - inset, cy - inset, iconPaint)
        c.drawLine(cx - inset, cy - inset, cx + inset, cy - inset, iconPaint)
        c.drawLine(cx + inset, cy - inset, cx + inset, cy + inset, iconPaint)
        c.drawLine(cx + inset, cy + inset, cx - inset, cy + inset, iconPaint)
    }

    private enum class DragMode { MOVE, TOP, BOTTOM, EXPAND }
    private var mode = DragMode.MOVE
    private var downX = 0f
    private var downY = 0f
    private var previousRect: FloatArray? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val r = frame
        val touch = k.dp(24).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                val iconX = r.right - k.dp(20).toFloat()
                val iconY = r.bottom - k.dp(20).toFloat()
                mode = when {
                    Math.hypot((e.x - iconX).toDouble(), (e.y - iconY).toDouble()) < k.dp(28) ->
                        DragMode.EXPAND
                    kotlin.math.abs(e.y - r.top) < touch && kotlin.math.abs(e.x - r.centerX()) < k.dp(54) ->
                        DragMode.TOP
                    kotlin.math.abs(e.y - r.bottom) < touch && kotlin.math.abs(e.x - r.centerX()) < k.dp(54) ->
                        DragMode.BOTTOM
                    r.contains(e.x, e.y) -> DragMode.MOVE
                    else -> return false
                }
                if (mode == DragMode.EXPAND) {
                    if (w >= 0.99f && h >= 0.99f && frameX <= 0.01f && frameY <= 0.01f) {
                        previousRect?.let { setFractions(it[0], it[1], it[2], it[3]) }
                    } else {
                        previousRect = floatArrayOf(frameX, frameY, w, h)
                        frameX = 0f
                        frameY = 0f
                        w = 1f
                        h = 1f
                    }
                    changed?.invoke(frameX, frameY, w, h)
                    invalidate()
                    return true
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (e.x - downX) / width
                val dy = (e.y - downY) / height
                downX = e.x
                downY = e.y
                when (mode) {
                    DragMode.MOVE -> {
                        frameX = (frameX + dx).coerceIn(0f, 1f - w)
                        frameY = (frameY + dy).coerceIn(0f, 1f - h)
                    }
                    DragMode.TOP -> {
                        val bottom = frameY + h
                        frameY = (frameY + dy).coerceIn(0f, bottom - HANDLE_MIN)
                        h = bottom - frameY
                    }
                    DragMode.BOTTOM -> {
                        h = (h + dy).coerceIn(HANDLE_MIN, 1f - frameY)
                    }
                    DragMode.EXPAND -> Unit
                }
                changed?.invoke(frameX, frameY, w, h)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(e)
    }

    fun setFractions(nx: Float, ny: Float, nw: Float, nh: Float) {
        frameX = nx.coerceIn(0f, 1f)
        frameY = ny.coerceIn(0f, 1f)
        w = nw.coerceIn(HANDLE_MIN, 1f - frameX)
        h = nh.coerceIn(HANDLE_MIN, 1f - frameY)
        invalidate()
    }
}
