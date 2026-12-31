package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.ArrayDeque
import java.util.Locale

/**
 * 12V 보조배터리 전압 실시간 라인 그래프.
 * - Y축: 12.3 ~ 14.7 V (0.3 V 간격 눈금, 사진과 동일)
 * - X축: 최근 10초 (9 ~ 0초 전)
 */
class LineGraphView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private data class Point(val t: Long, val v: Double)

    var title = "배터리전압 V"
    var minValue = 12.3
    var maxValue = 14.7
    var windowMs = 10000L

    var textScale: Float = 1f
        set(v) {
            field = v
            invalidate()
        }

    private val points = ArrayDeque<Point>()
    private val density = resources.displayMetrics.density
    private var lastValue: Double? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE8E8E8.toInt()
        style = Paint.Style.STROKE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E4D2B.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E676.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x6600E676
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val rect = RectF()

    fun addValue(t: Long, v: Double) {
        if (v.isNaN() || v.isInfinite()) return
        lastValue = v
        points.addLast(Point(t, v))
        while (points.size > 1 && t - points.peekFirst().t > windowMs * 2) {
            points.removeFirst()
        }
        while (points.size > 1200) {
            points.removeFirst()
        }
        invalidate()
    }

    private fun fitSize(paint: Paint, text: String, start: Float, maxWidth: Float): Float {
        paint.textSize = start
        var size = start
        while (size > 6f && paint.measureText(text) > maxWidth) {
            size -= 1f
            paint.textSize = size
        }
        return size
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 1.5f * density
        val corner = minOf(w, h) * 0.07f
        rect.set(pad, pad, w - pad, h - pad)
        bgPaint.shader = null
        bgPaint.color = 0xFF030603.toInt()
        canvas.drawRoundRect(rect, corner, corner, bgPaint)

        val left = w * 0.155f
        val right = w - 6f * density
        val top = h * 0.20f
        val bottom = h * 0.84f
        val plotW = right - left
        val plotH = bottom - top
        if (plotW <= 4f || plotH <= 4f) return

        // 제목
        fitSize(titlePaint, title, h * 0.105f * textScale, w * 0.92f)
        canvas.drawText(title, w / 2f, h * 0.145f, titlePaint)

        // Y축 눈금: 14.7 ~ 12.3, 0.3 간격 (9개)
        val axisSize = h * 0.070f * textScale
        axisPaint.textSize = axisSize
        axisPaint.textAlign = Paint.Align.RIGHT
        val steps = 8
        for (i in 0..steps) {
            val v = maxValue - i * 0.3
            val y = top + (i.toFloat() / steps) * plotH
            canvas.drawLine(left, y, right, y, gridPaint)
            val label = String.format(Locale.US, "%.1f", v)
            canvas.drawText(label, left - 3f * density, y + axisSize * 0.36f, axisPaint)
        }

        // X축 라벨: 9 ~ 0 (초 전)
        axisPaint.textAlign = Paint.Align.CENTER
        val xLabelSize = h * 0.064f * textScale
        axisPaint.textSize = xLabelSize
        for (sec in 9 downTo 0) {
            val x = right - (sec / 10f) * plotW
            canvas.drawText(sec.toString(), x, bottom + xLabelSize * 1.25f, axisPaint)
        }

        // 데이터 선
        val now = System.currentTimeMillis()
        val range = maxValue - minValue
        val startT = now - windowMs
        path.reset()
        var started = false
        for (p in points) {
            if (p.t < startT) continue
            val x = right - ((now - p.t).toFloat() / windowMs.toFloat()) * plotW
            val frac = ((maxValue - p.v) / range).coerceIn(0.0, 1.0)
            val y = top + (frac * plotH).toFloat()
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }

        if (started) {
            // 화면 밖으로 나가는 부분을 자르기 위해 clip
            canvas.save()
            canvas.clipRect(left, 0f, right, bottom + xLabelSize)
            canvas.drawPath(path, glowPaint)
            canvas.drawPath(path, linePaint)
            canvas.restore()
        } else if (lastValue != null) {
            // 창(window) 밖 데이터만 남았을 때: 현재 값으로 짧은 점 표시
            val frac = ((maxValue - lastValue!!) / range).coerceIn(0.0, 1.0)
            val y = top + (frac * plotH).toFloat()
            canvas.drawCircle(right, y, 3f * density, linePaint)
        } else {
            axisPaint.textAlign = Paint.Align.CENTER
            axisPaint.textSize = h * 0.09f
            axisPaint.color = 0xFF6B8F72.toInt()
            canvas.drawText("데이터 없음", w / 2f, top + plotH / 2f, axisPaint)
            axisPaint.color = Color.WHITE
        }

        borderPaint.strokeWidth = 1.6f * density
        canvas.drawRoundRect(rect, corner, corner, borderPaint)
    }
}
