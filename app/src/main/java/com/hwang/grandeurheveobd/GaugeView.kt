package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
 * - 상단 중앙 제목 / 원호 눈금 + 흰 바늘(빨간 센터 라인) / 큰 노란 현재값 / 단위 / 최고·최저 피크
 * - v1.1: 눈금 숫자·피크 글씨 1.5배 확대, 원호 위 최고(빨강)/최저(하늘색) 삼각형 마커 표시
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

    /**
     * v1.2: 최고/최저 피크 글씨 가로 정렬.
     * 가용전력 박스가 두 게이지 경계선 아래쪽에 걸치므로, 전류 게이지는 LEFT, 전압 게이지는 RIGHT 로
     * 밀어 박스와 겹치지 않게 한다(기본 CENTER).
     */
    var peakAlign: Paint.Align = Paint.Align.CENTER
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
    private val needleCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF3B30.toInt()   // 흰 바늘 가운데에 겹치는 빨간 센터 라인
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val peakMarkerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val peakMarkerEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF050607.toInt()
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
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

    /** 원호 위에 피크(최고/최저) 위치를 표시하는 작은 삼각형 마커. 범위를 벗어나면 양 끝에 클램프. */
    private fun drawPeakMarker(canvas: Canvas, cx: Float, cy: Float, r: Float, peak: Double, color: Int) {
        val frac = ((peak - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
        val a = Math.toRadians((180.0 + 180.0 * frac).toDouble())
        val cosA = cos(a).toFloat()
        val sinA = sin(a).toFloat()
        val tip = r + 7f * density
        val base = r - 4.5f * density
        val half = 5.5f * density
        val path = Path()
        path.moveTo(cx + tip * cosA, cy + tip * sinA)
        path.lineTo(cx + base * cosA - half * sinA, cy + base * sinA + half * cosA)
        path.lineTo(cx + base * cosA + half * sinA, cy + base * sinA - half * cosA)
        path.close()
        peakMarkerPaint.color = color
        canvas.drawPath(path, peakMarkerPaint)
        peakMarkerEdgePaint.strokeWidth = 1.2f * density
        canvas.drawPath(path, peakMarkerEdgePaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 매트 검정 셀 배경 (직선 격자)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w / 2f
        // v1.1: 피크(최고/최저) 글씨를 1.5배(0.060h -> 0.090h)로 키우면서 하단 여백을 확보하기 위해
        // 게이지 중심과 현재값을 v1.0(cy 0.50h, 값 0.60h)보다 살짝 위로 올렸다.
        val cy = h * 0.465f
        val r = min(w * 0.35f, h * 0.29f)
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

        // 바늘 (숫자 아래에 깔리도록 눈금 숫자보다 먼저 그림)
        if (value != null) {
            val frac = ((displayValue - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
            val a = Math.toRadians((startAngle + sweep * frac).toDouble())
            val cosA = cos(a).toFloat()
            val sinA = sin(a).toFloat()
            needlePaint.strokeWidth = 4.5f * density
            canvas.drawLine(cx, cy, cx + r * 0.86f * cosA, cy + r * 0.86f * sinA, needlePaint)
            // 흰 바늘 가운데에 빨간 센터 라인 한 줄을 바늘 끝까지 겹쳐 그린다
            needleCenterPaint.strokeWidth = 1.8f * density
            canvas.drawLine(cx, cy, cx + r * 0.86f * cosA, cy + r * 0.86f * sinA, needleCenterPaint)
            canvas.drawCircle(cx, cy, 4.5f * density, hubPaint)
        }

        // 피크 마커: 원호 위에 최저(하늘색 #38BDF8) → 최고(빨강 #FF5252) 순서로 실시간 표시
        peakMin?.let { drawPeakMarker(canvas, cx, cy, r, it, 0xFF38BDF8.toInt()) }
        peakMax?.let { drawPeakMarker(canvas, cx, cy, r, it, 0xFFFF5252.toInt()) }

        // 눈금 숫자 5개: 양 끝은 호 바깥, 나머지 3개는 호 안쪽
        // v1.1: 눈금 숫자 폰트 1.5배 (0.060h -> 0.090h)
        val tickSize = h * 0.090f * textScale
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

        // 제목 (셀 상단 중앙) — v1.1: 원호/피크 마커 쪽 여유를 위해 v1.0(0.035h)보다 살짝 위로
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.color = Color.WHITE
        val titleSize = fitSize(labelPaint, title, h * 0.085f * textScale, w * 0.92f)
        canvas.drawText(title, cx, h * 0.025f + titleSize, labelPaint)

        // 현재값 (게이지 아래 중앙, 큰 노란 숫자)
        // v1.2: 가용전력 박스가 하단 안쪽 모서리를 덮으므로, 글씨 배율로 값이 커져도 박스 위(0.67h)를
        // 넘지 않도록 값 폰트를 h*0.22 로 제한한다 (기본 배율 100%에서는 0.185h 그대로 → 변화 없음).
        val valueText = if (value == null) "--" else fmt(value!!, decimals)
        val valueStart = if (peakAlign == Paint.Align.CENTER) h * 0.185f * textScale else min(h * 0.185f * textScale, h * 0.22f)
        fitSize(valuePaint, valueText, valueStart, w * 0.80f)
        val valueCenterY = h * 0.57f
        val valueBaseline = valueCenterY - (valuePaint.descent() + valuePaint.ascent()) / 2f
        canvas.drawText(valueText, cx, valueBaseline, valuePaint)

        // 단위
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.color = Color.WHITE
        if (unit.isNotEmpty()) {
            val unitSize = fitSize(labelPaint, unit, h * 0.062f * textScale, w * 0.5f)
            val unitCenterY = valueCenterY + valuePaint.textSize * 0.58f + unitSize * 0.55f
            val unitBaseline = unitCenterY - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(unit, cx, unitBaseline, labelPaint)
        }

        // 피크 기록 (v1.1: 폰트 크기 v1.0의 정확히 1.5배 — 0.060h -> 0.090h, 두 줄 간격 1.20배)
        // v1.2: peakAlign 이 LEFT/RIGHT 이면 박스 반대쪽으로 붙여 그리므로 최대 폭을 0.58w 로 제한한다
        // (박스는 전류 게이지 오른쪽 34%, 전압 게이지 왼쪽 34% 를 덮는다 → 겹침 0).
        labelPaint.textAlign = peakAlign
        labelPaint.color = Color.WHITE
        val peakMaxWidth = if (peakAlign == Paint.Align.CENTER) w * 0.90f else w * 0.58f
        val peakSize = fitSize(labelPaint, "최고: -000.0", h * 0.090f * textScale, peakMaxWidth)
        val peakX = when (peakAlign) {
            Paint.Align.LEFT -> w * 0.045f
            Paint.Align.RIGHT -> w * 0.955f
            else -> cx
        }
        val maxText = "최고: " + (peakMax?.let { fmt(it, peakDecimals) } ?: "--")
        val minText = "최저: " + (peakMin?.let { fmt(it, peakDecimals) } ?: "--")
        canvas.drawText(maxText, peakX, h * 0.845f, labelPaint)
        canvas.drawText(minText, peakX, h * 0.845f + peakSize * 1.20f, labelPaint)
        labelPaint.textAlign = Paint.Align.CENTER

        if (animating) postInvalidateOnAnimation()
    }
}
