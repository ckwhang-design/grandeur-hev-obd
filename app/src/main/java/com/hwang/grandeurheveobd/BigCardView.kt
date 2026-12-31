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
 * 하단 우측 큰 카드 3개 (모터회전수 / 엔진회전수 / 엔진부하).
 * 검정 그라데이션 + 흰 테두리 + 초대형 노란 숫자.
 */
class BigCardView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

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
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF0F0F0.toInt()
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
        val corner = min(w, h) * 0.085f
        rect.set(pad, pad, w - pad, h - pad)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xFF565C62.toInt(), 0xFF22262A.toInt(), 0xFF020302.toInt()),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, corner, corner, bgPaint)

        // 라벨 (상단)
        val labelStart = h * 0.145f * textScale
        fitSize(labelPaint, label, labelStart, w * 0.90f)
        val labelBaseline = h * 0.035f + labelPaint.textSize
        canvas.drawText(label, w / 2f, labelBaseline, labelPaint)

        // 값 (가운데)
        fitSize(valuePaint, valueText, h * 0.40f * textScale, w * 0.88f)
        val valueCenterY = h * 0.54f
        val valueBaseline = valueCenterY - (valuePaint.descent() + valuePaint.ascent()) / 2f
        canvas.drawText(valueText, w / 2f, valueBaseline, valuePaint)

        // 단위 (하단)
        if (unitText.isNotEmpty()) {
            fitSize(unitPaint, unitText, h * 0.135f * textScale, w * 0.85f)
            val unitCenterY = h * 0.875f
            val unitBaseline = unitCenterY - (unitPaint.descent() + unitPaint.ascent()) / 2f
            canvas.drawText(unitText, w / 2f, unitBaseline, unitPaint)
        }

        borderPaint.strokeWidth = 2.0f * density
        canvas.drawRoundRect(rect, corner, corner, borderPaint)
    }
}
