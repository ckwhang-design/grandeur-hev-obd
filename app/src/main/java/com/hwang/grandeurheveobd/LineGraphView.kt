package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.ArrayDeque
import java.util.Locale

/**
 * 직선 격자 셀용 12V 배터리 전압 그래프.
 * - 셀 상단 중앙 제목: "배터리 전압 13.0 V" (숫자만 노란색 강조, 실시간 갱신)
 * - 셀 전체를 그래프가 채운다 (미니 카드 없음)
 * - Y축: 12.3 ~ 14.7 V (0.3 V 간격 9개 눈금) / X축: 최근 10초
 */
class LineGraphView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private data class Point(val t: Long, val v: Double)

    var minValue = 12.3
    var maxValue = 14.7
    var windowMs = 10000L

    private var titlePrefix = "배터리 전압 "
    private var titleSuffix = " V"
    private var titleValueText = "--"

    var textScale: Float = 1f
        set(v) {
            field = v
            invalidate()
        }

    private val points = ArrayDeque<Point>()
    private val density = resources.displayMetrics.density
    private var lastValue: Double? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF050607.toInt()
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E3A2B.toInt()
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
        color = 0x5500E676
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
        textAlign = Paint.Align.LEFT
    }
    private val titleValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFEB3B.toInt()
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val path = Path()

    fun setupTitle(prefix: String, suffix: String) {
        titlePrefix = prefix
        titleSuffix = suffix
        invalidate()
    }

    fun setValueText(text: String) {
        if (titleValueText == text) return
        titleValueText = text
        invalidate()
    }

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

    private fun drawTitle(canvas: Canvas, w: Float, h: Float) {
        val startSize = h * 0.095f * textScale
        titlePaint.textSize = startSize
        titleValuePaint.textSize = startSize
        val total0 = titlePaint.measureText(titlePrefix) + titleValuePaint.measureText(titleValueText) + titlePaint.measureText(titleSuffix)
        val maxW = w * 0.94f
        var size = startSize
        if (total0 > maxW && total0 > 0f) {
            size = startSize * maxW / total0
            titlePaint.textSize = size
            titleValuePaint.textSize = size
        }
        val wPrefix = titlePaint.measureText(titlePrefix)
        val wValue = titleValuePaint.measureText(titleValueText)
        val wSuffix = titlePaint.measureText(titleSuffix)
        val total = wPrefix + wValue + wSuffix
        var x = (w - total) / 2f
        val baseline = h * 0.035f + size
        canvas.drawText(titlePrefix, x, baseline, titlePaint)
        x += wPrefix
        canvas.drawText(titleValueText, x, baseline, titleValuePaint)
        x += wValue
        canvas.drawText(titleSuffix, x, baseline, titlePaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 매트 검정 셀 배경
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 제목 "배터리 전압 13.0 V"
        drawTitle(canvas, w, h)

        // 축 / 플롯 영역 계산
        val xLabelSize = h * 0.052f * textScale
        val axisSize = h * 0.056f * textScale
        axisPaint.textSize = axisSize
        val maxLabelW = axisPaint.measureText("14.7")
        val left = maxLabelW + w * 0.025f
        val right = w - w * 0.025f
        val top = h * 0.155f
        val bottom = h - xLabelSize * 1.7f
        val plotW = right - left
        val plotH = bottom - top
        if (plotW <= 4f || plotH <= 4f) return

        // Y축 눈금: 14.7 ~ 12.3, 0.3 간격 (9개)
        axisPaint.textAlign = Paint.Align.RIGHT
        axisPaint.textSize = axisSize
        val steps = 8
        for (i in 0..steps) {
            val v = maxValue - i * 0.3
            val y = top + (i.toFloat() / steps) * plotH
            canvas.drawLine(left, y, right, y, gridPaint)
            val label = String.format(Locale.US, "%.1f", v)
            canvas.drawText(label, left - w * 0.008f, y + axisSize * 0.36f, axisPaint)
        }

        // X축 라벨: 9 ~ 0 (초 전) — 마지막 0은 오른쪽 끝
        axisPaint.textAlign = Paint.Align.CENTER
        axisPaint.textSize = xLabelSize
        for (sec in 9 downTo 0) {
            val x = right - (sec / 10f) * plotW
            canvas.drawText(sec.toString(), x, bottom + xLabelSize * 1.3f, axisPaint)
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
            canvas.save()
            canvas.clipRect(left, top - 4f * density, right, bottom + 4f * density)
            canvas.drawPath(path, glowPaint)
            canvas.drawPath(path, linePaint)
            canvas.restore()
        } else if (lastValue != null) {
            val frac = ((maxValue - lastValue!!) / range).coerceIn(0.0, 1.0)
            val y = top + (frac * plotH).toFloat()
            canvas.drawCircle(right, y, 3f * density, linePaint)
        } else {
            axisPaint.textAlign = Paint.Align.CENTER
            axisPaint.textSize = h * 0.075f
            axisPaint.color = 0xFF6B8F72.toInt()
            canvas.drawText("데이터 없음", w / 2f, top + plotH / 2f, axisPaint)
            axisPaint.color = Color.WHITE
        }
    }
}
