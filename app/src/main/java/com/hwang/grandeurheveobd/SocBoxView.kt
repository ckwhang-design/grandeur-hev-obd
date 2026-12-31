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
 * 배터리팩 잔량(SOC) 박스 (v1.4).
 *
 * 상단 중앙(`배터리팩 전류`) · 상단 우측(`배터리팩 전압`) 게이지의 경계선 위, 상단 줄 하단에
 * 붙는 매트 검정(#050607) + 1dp 단선(#4A5568) 박스. (v1.2 가용전력 박스와 같은 위치·크기)
 *  - 1행: `배터리팩 잔량` (선명한 흰색)
 *  - 2행: `36.0%` (숫자 크게, `%` 살짝 작게, 기본 연녹색 #AEEA00)
 *    - 25% 미만: 주황(#FFAB40), 15% 미만: 빨강(#FF5252)으로 바뀌어 직관적
 *  - 미수신이면 `--.-%` (회청색)
 *
 * 값은 BMS `7E4 | 21 01` 응답의 p[4] × 0.5 (u8, scale 0.5) — 전류·전압과 같은 응답(respCache 공유)이라
 * 추가 통신 0회. 실차 5개 스캔 검증: 10:32 49.0% → 11:23 49.0% → 11:24 48.0% → 11:26 47.0% → 12:14 36.0%.
 */
class SocBoxView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var socPct: Double? = null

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
    }

    private val normalColor = 0xFFAEEA00.toInt() // 연녹색 — 정상 구간
    private val warnColor = 0xFFFFAB40.toInt()   // 주황 — 25% 미만
    private val lowColor = 0xFFFF5252.toInt()    // 빨강 — 15% 미만
    private val dashColor = 0xFF90A4AE.toInt()   // 회청색 — 미수신

    fun setSoc(pct: Double?) {
        val v = pct?.takeIf { !it.isNaN() && !it.isInfinite() }
        if (v == socPct) return
        socPct = v
        invalidate()
    }

    private fun fitSize(paint: Paint, text: String, start: Float, maxWidth: Float): Float {
        paint.textSize = start
        var size = start
        while (size > 8f && paint.measureText(text) > maxWidth) {
            size -= 1.0f
            paint.textSize = size
        }
        return size
    }

    private fun baseline(paint: Paint, centerY: Float): Float =
        centerY - (paint.descent() + paint.ascent()) / 2f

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

        // 1행: 배터리팩 잔량 (v1.4.4 — 8자로 늘어난 만큼 좌우 여백을 줄여 글자를 키운다)
        val titleText = "배터리팩 잔량"
        val titleSize = fitSize(titlePaint, titleText, min(h * 0.20f * textScale, h * 0.22f), w * 0.95f)
        val titleCenterY = h * 0.235f
        canvas.drawText(titleText, cx, baseline(titlePaint, titleCenterY), titlePaint)

        // 2행: 36.0% — 숫자 크게, % 살짝 작게, 가운데 정렬 (3행 라벨 없음)
        val soc = socPct
        val valueText = if (soc != null) String.format(Locale.US, "%.1f", soc) else "--.-"
        val unitText = "%"
        val valueColor = when {
            soc == null -> dashColor
            soc < 15.0 -> lowColor
            soc < 25.0 -> warnColor
            else -> normalColor
        }

        val titleBottom = titleCenterY + titleSize * 0.52f
        val valueCenterY = (titleBottom + h) / 2f
        val availableH = h - titleBottom

        var numSize = h * 0.50f * textScale
        var unitSize = numSize * 0.55f
        val gap = { ns: Float -> ns * 0.04f }
        val measureRow = {
            numPaint.textSize = numSize
            unitPaint.textSize = unitSize
            numPaint.measureText(valueText) + gap(numSize) + unitPaint.measureText(unitText)
        }
        var total = measureRow()
        val maxRowW = w * 0.88f
        if (total > maxRowW) {
            val k = maxRowW / total
            numSize *= k
            unitSize *= k
            total = measureRow()
        }
        // 세로 여유(제목 아래 ~ 박스 하단)를 넘지 않도록 제한
        val maxNumByHeight = availableH * 0.82f
        if (numSize > maxNumByHeight) {
            val k = maxNumByHeight / numSize
            numSize *= k
            unitSize *= k
            total = measureRow()
        }

        numPaint.textSize = numSize
        unitPaint.textSize = unitSize
        numPaint.color = valueColor
        unitPaint.color = valueColor

        var x = cx - total / 2f
        val numBaseline = baseline(numPaint, valueCenterY)
        val unitBaseline = baseline(unitPaint, valueCenterY + numSize * 0.06f)
        canvas.drawText(valueText, x, numBaseline, numPaint)
        x += numPaint.measureText(valueText) + gap(numSize)
        canvas.drawText(unitText, x, unitBaseline, unitPaint)
    }
}
