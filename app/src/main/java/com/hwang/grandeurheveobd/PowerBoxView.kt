package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.min

/**
 * 가용전력 박스 (v1.2).
 *
 * 상단 중앙(`배터리팩 전류`) · 상단 우측(`배터리팩 전압`) 게이지의 경계선 위, 상단 줄 하단에
 * 붙는 매트 검정(#050607) + 1dp 단선(#4A5568) 박스.
 *  - 1행: `가용전력` (작고 선명한 흰색)
 *  - 2행: `45kW/56kW` (충전=노랑 #FFEB3B, 방전=연녹색 #AEEA00)
 *  - 3행: `충전` / `방전` (각 숫자 아래 작은 색상 라벨)
 *
 * 값은 BMS `7E4 | 21 01` 응답(p[5:7] 가용 최대 충전 kW, p[7:9] 가용 최대 방전 kW, ÷100)을
 * 그대로 받는다 — 추가 통신 0회. 미수신이면 `--kW/--kW`.
 */
class PowerBoxView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var chargeKw: Double? = null
    private var dischargeKw: Double? = null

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
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4A5568.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        color = 0xFFE6EDF3.toInt()
    }
    private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        color = 0xFF90A4AE.toInt()
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val chargeColor = 0xFFFFEB3B.toInt()    // 노랑 — 충전
    private val dischargeColor = 0xFFAEEA00.toInt() // 연녹색 — 방전

    fun setPowers(charge: Double?, discharge: Double?) {
        val c = charge?.takeIf { !it.isNaN() && !it.isInfinite() }
        val d = discharge?.takeIf { !it.isNaN() && !it.isInfinite() }
        if (c == chargeKw && d == dischargeKw) return
        chargeKw = c
        dischargeKw = d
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

    private fun baseline(paint: Paint, centerY: Float): Float =
        centerY - (paint.descent() + paint.ascent()) / 2f

    private fun fmtKw(v: Double): String = String.format(Locale.US, "%.0f", v)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 매트 검정 바탕 + 1dp 단선 테두리 (격자 선과 같은 색)
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        val half = borderPaint.strokeWidth / 2f
        canvas.drawRect(half, half, w - half, h - half, borderPaint)

        val cx = w / 2f

        // 1행: 가용전력
        val titleSize = fitSize(titlePaint, "가용전력", min(h * 0.20f * textScale, h * 0.22f), w * 0.86f)
        val titleCenterY = h * 0.215f
        canvas.drawText("가용전력", cx, baseline(titlePaint, titleCenterY), titlePaint)

        // 2행: 45kW/56kW — 숫자 크게, 단위·슬래시 작게
        val chargeText = chargeKw?.let { fmtKw(it) } ?: "--"
        val dischargeText = dischargeKw?.let { fmtKw(it) } ?: "--"

        var numSize = h * 0.36f * textScale
        var unitSize = h * 0.19f * textScale
        var sepSize = h * 0.30f * textScale

        val gapNumUnit = { ns: Float -> ns * 0.03f }
        val gapSep = { ss: Float -> ss * 0.22f }
        val measureRow = {
            numPaint.textSize = numSize
            unitPaint.textSize = unitSize
            sepPaint.textSize = sepSize
            numPaint.measureText(chargeText) + gapNumUnit(numSize) + unitPaint.measureText("kW") +
                gapSep(sepSize) + sepPaint.measureText("/") + gapSep(sepSize) +
                numPaint.measureText(dischargeText) + gapNumUnit(numSize) + unitPaint.measureText("kW")
        }
        var total = measureRow()
        val maxRowW = w * 0.90f
        if (total > maxRowW) {
            val k = maxRowW / total
            numSize *= k
            unitSize *= k
            sepSize *= k
            total = measureRow()
        }
        // 세로 여유(제목 아래 ~ 라벨 위)를 넘지 않도록 숫자 크기 한 번 더 제한
        val labelSize = fitSize(labelPaint, "충전 방전", min(h * 0.135f * textScale, h * 0.15f), w * 0.40f)
        val labelCenterY = h * 0.870f
        val titleBottom = titleCenterY + titleSize * 0.52f
        val labelTop = labelCenterY - labelSize * 0.60f
        val numCenterY = h * 0.565f
        val maxNumByHeight = (labelTop - titleBottom) * 0.78f
        if (numSize > maxNumByHeight) {
            val k = maxNumByHeight / numSize
            numSize *= k
            unitSize *= k
            sepSize *= k
            total = measureRow()
        }

        numPaint.textSize = numSize
        unitPaint.textSize = unitSize
        sepPaint.textSize = sepSize

        var x = cx - total / 2f
        val numBaseline = baseline(numPaint, numCenterY)
        val unitBaseline = baseline(unitPaint, numCenterY + numSize * 0.10f)
        val sepBaseline = baseline(sepPaint, numCenterY)

        // 충전: 숫자 + kW
        numPaint.color = chargeColor
        val chargeStart = x
        canvas.drawText(chargeText, x, numBaseline, numPaint)
        x += numPaint.measureText(chargeText) + gapNumUnit(numSize)
        canvas.drawText("kW", x, unitBaseline, unitPaint)
        x += unitPaint.measureText("kW")
        val chargeEnd = x

        // 슬래시
        x += gapSep(sepSize)
        canvas.drawText("/", x, sepBaseline, sepPaint)
        x += sepPaint.measureText("/") + gapSep(sepSize)

        // 방전: 숫자 + kW
        numPaint.color = dischargeColor
        val dischargeStart = x
        canvas.drawText(dischargeText, x, numBaseline, numPaint)
        x += numPaint.measureText(dischargeText) + gapNumUnit(numSize)
        canvas.drawText("kW", x, unitBaseline, unitPaint)
        x += unitPaint.measureText("kW")
        val dischargeEnd = x

        // 3행: 충전 / 방전 라벨 (각 숫자 그룹 아래 중앙)
        labelPaint.textSize = labelSize
        labelPaint.color = chargeColor
        canvas.drawText("충전", (chargeStart + chargeEnd) / 2f, baseline(labelPaint, labelCenterY), labelPaint)
        labelPaint.color = dischargeColor
        canvas.drawText("방전", (dischargeStart + dischargeEnd) / 2f, baseline(labelPaint, labelCenterY), labelPaint)
    }
}
