package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * 하단 좌측 3x2 그리드의 작은 타일 (검정 배경 + 초록 그라데이션 밴드 + 노란 큰 숫자).
 * 상단 좌측의 미니 '배터리전압' 카드에도 재사용한다.
 */
class TileView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var label = ""
    private var valueText = "--"
    private var unitText = ""

    var textScale: Float = 1f
        set(v) {
            field = v
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE8E8E8.toInt()
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFEB3B.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val rect = RectF()
    private val band = RectF()

    fun setup(label: String, unit: String) {
        this.label = label
        this.unitText = unit
        invalidate()
    }

    fun setValue(value: String) {
        this.valueText = value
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
        val corner = min(w, h) * 0.11f
        rect.set(pad, pad, w - pad, h - pad)
        bgPaint.color = 0xFF040404.toInt()
        canvas.drawRoundRect(rect, corner, corner, bgPaint)

        val bandTop = h * 0.255f
        val bandBottom = h * 0.765f
        band.set(pad, bandTop, w - pad, bandBottom)
        greenPaint.shader = LinearGradient(
            0f, bandTop, 0f, bandBottom,
            intArrayOf(0xFF7CE28A.toInt(), 0xFF2FAF46.toInt(), 0xFF0B4F1B.toInt()),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(band, greenPaint)

        // 라벨 (상단 밴드)
        fitSize(labelPaint, label, h * 0.195f * textScale, w * 0.94f)
        canvas.drawText(label, w / 2f, bandTop - h * 0.045f, labelPaint)

        // 값 (초록 밴드 가운데)
        fitSize(valuePaint, valueText, h * 0.42f * textScale, w * 0.90f)
        val cyBand = (bandTop + bandBottom) / 2f
        val valueBaseline = cyBand - (valuePaint.descent() + valuePaint.ascent()) / 2f
        canvas.drawText(valueText, w / 2f, valueBaseline, valuePaint)

        // 단위 (하단 밴드)
        if (unitText.isNotEmpty()) {
            fitSize(unitPaint, unitText, h * 0.185f * textScale, w * 0.9f)
            canvas.drawText(unitText, w / 2f, h * 0.945f, unitPaint)
        }

        borderPaint.strokeWidth = 1.8f * density
        canvas.drawRoundRect(rect, corner, corner, borderPaint)
    }
}
