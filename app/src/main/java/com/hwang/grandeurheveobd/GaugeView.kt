package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 직선 격자 셀용 반원(180°) 아날로그 게이지.
 * - 셀 배경: 매트 검정 단색 (테두리/둥근 모서리 없음 — 격자 선은 레이아웃이 그림)
 * - 상단 중앙 제목 / 원호 눈금 + 흰 바늘 / 큰 노란 현재값 / 단위 / 최고·최저 피크
 */
class GaugeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var title = ""
    private var unit = ""
    private var minValue = 0.0
    private var maxValue = 100.0
    private var decimals = 1
    private var peakDecimals = 1

    private var value: Double? = null
    private var peakMax: Double? = null
    private var peakMin: Double? = null

    private var hasValue = false
    private var displayValue = 0.0
    private var animFrom = 0.0
    private var animTo = 0.0
    private var animStart = 0L
    private var animating = false

    var textScale: Float = 1f
        set(v) {
            field = v
            invalidate()
        }

    private val density = resources.displayMetrics.density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF050607.toInt()
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = 0xFFFFEB3B.toInt()
    }

    fun setup(title: String, unit: String, min: Double, max: Double, decimals: Int, peakDecimals: Int) {
        this.title = title
        this.unit = unit
        this.minValue = min
        this.maxValue = max
        this.decimals = decimals
        this.peakDecimals = peakDecimals
        invalidate()
    }

    fun setValue(v: Double?) {
        if (v == null || v.isNaN() || v.isInfinite()) {
            value = null
            invalidate()
            return
        }
        val pmax = peakMax
        if (pmax == null || v > pmax) peakMax = v
        val pmin = peakMin
        if (pmin == null || v < pmin) peakMin = v

        if (!hasValue) {
            displayValue = v
            animTo = v
            hasValue = true
            animating = false
        } else {
            animFrom = displayValue
            animTo = v
            animStart = System.currentTimeMillis()
            animating = true
        }
        value = v
        invalidate()
    }

    fun resetPeaks() {
        peakMax = null
        peakMin = null
        invalidate()
    }

    private fun fitSize(paint: Paint, text: String, start: Float, maxWidth: Float): Float {
        paint.textSize = start
        var size = start
        while (size > 8f && paint.measureText(text) > maxWidth) {
            size -= 1.5f
            paint.textSize = size
        }
        return size
    }

    private fun fmt(x: Double, d: Int): String {
        val threshold = 0.5 * Math.pow(10.0, -d.toDouble())
        val y = if (abs(x) < threshold) 0.0 else x
        return String.format(Locale.US, "%.${d}f", y)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 매트 검정 셀 배경 (직선 격자)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w / 2f
        val cy = h * 0.50f
        val r = min(w * 0.35f, h * 0.30f)
        val startAngle = 180f
        val sweep = 180f

        // 바늘 애니메이션 진행
        if (animating) {
            val t = (System.currentTimeMillis() - animStart).toFloat() / 350f
            if (t >= 1f) {
                displayValue = animTo
                animating = false
            } else {
                displayValue = animFrom + (animTo - animFrom) * t
            }
        }

        // 눈금 (21개, 5개마다 큰 눈금)
        for (i in 0..20) {
            val f = i / 20f
            val a = Math.toRadians((startAngle + sweep * f).toDouble())
            val major = i % 5 == 0
            val outer = r
            val inner = if (major) r * 0.89f else r * 0.95f
            tickPaint.strokeWidth = (if (major) 2.2f else 1.1f) * density
            tickPaint.color = if (major) 0xFFFFFFFF.toInt() else 0xFFC0C8D0.toInt()
            val cosA = cos(a).toFloat()
            val sinA = sin(a).toFloat()
            canvas.drawLine(cx + inner * cosA, cy + inner * sinA, cx + outer * cosA, cy + outer * sinA, tickPaint)
        }

        // 눈금 숫자 5개: 양 끝은 호 바깥, 나머지 3개는 호 안쪽
        val tickSize = h * 0.060f * textScale
        textPaint.color = Color.WHITE
        for (k in 0..4) {
            val f = k / 4f
            val v = minValue + (maxValue - minValue) * f
            val a = Math.toRadians((startAngle + sweep * f).toDouble())
            val label = fmt(v, if (abs(v - Math.round(v).toDouble()) < 0.0001) 0 else 1)
            val size = fitSize(textPaint, label, tickSize, w * 0.22f)
            val labelRadius = if (k == 0 || k == 4) r + size * 1.05f + 2f * density else r * 0.70f
            val x = cx + labelRadius * cos(a).toFloat()
            val y = cy + labelRadius * sin(a).toFloat()
            val baseline = y - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, x, baseline, textPaint)
        }

        // 바늘 (숫자 아래에 깔리도록 먼저 그림)
        if (value != null) {
            val frac = ((displayValue - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
            val a = Math.toRadians((startAngle + sweep * frac).toDouble())
            val cosA = cos(a).toFloat()
            val sinA = sin(a).toFloat()
            needlePaint.strokeWidth = 3f * density
            canvas.drawLine(cx, cy, cx + r * 0.86f * cosA, cy + r * 0.86f * sinA, needlePaint)
            canvas.drawCircle(cx, cy, 4.5f * density, hubPaint)
        }

        // 제목 (셀 상단 중앙)
        labelPaint.color = Color.WHITE
        val titleSize = fitSize(labelPaint, title, h * 0.085f * textScale, w * 0.92f)
        canvas.drawText(title, cx, h * 0.035f + titleSize, labelPaint)

        // 현재값 (게이지 아래 중앙, 큰 노란 숫자)
        val valueText = if (value == null) "--" else fmt(value!!, decimals)
        fitSize(valuePaint, valueText, h * 0.185f * textScale, w * 0.80f)
        val valueCenterY = h * 0.60f
        val valueBaseline = valueCenterY - (valuePaint.descent() + valuePaint.ascent()) / 2f
        canvas.drawText(valueText, cx, valueBaseline, valuePaint)

        // 단위
        labelPaint.color = Color.WHITE
        if (unit.isNotEmpty()) {
            val unitSize = fitSize(labelPaint, unit, h * 0.062f * textScale, w * 0.5f)
            val unitCenterY = valueCenterY + valuePaint.textSize * 0.58f + unitSize * 0.55f
            val unitBaseline = unitCenterY - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(unit, cx, unitBaseline, labelPaint)
        }

        // 피크 기록
        labelPaint.color = Color.WHITE
        val peakSize = fitSize(labelPaint, "최고: -000.0", h * 0.060f * textScale, w * 0.90f)
        val maxText = "최고: " + (peakMax?.let { fmt(it, peakDecimals) } ?: "--")
        val minText = "최저: " + (peakMin?.let { fmt(it, peakDecimals) } ?: "--")
        canvas.drawText(maxText, cx, h * 0.845f, labelPaint)
        canvas.drawText(minText, cx, h * 0.845f + peakSize * 1.25f, labelPaint)

        if (animating) postInvalidateOnAnimation()
    }
}
