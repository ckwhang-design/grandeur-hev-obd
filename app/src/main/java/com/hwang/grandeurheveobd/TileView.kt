package com.hwang.grandeurheveobd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * 하단 좌측 3x2 직선 격자의 작은 셀.
 * - 매트 검정 배경 (둥근 모서리/테두리/그라데이션 없음 — 1dp 격자 선은 레이아웃이 그림)
 * - 좌상단 흰색 제목 / 가운데 큰 노란 숫자 / 하단 작은 흰색 단위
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

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF050607.toInt()
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFEB3B.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD5DDE3.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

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

        // 매트 검정 셀 배경
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 제목 (좌상단)
        val padX = w * 0.05f
        fitSize(labelPaint, label, h * 0.215f * textScale, w - padX * 2f)
        val labelSize = labelPaint.textSize
        canvas.drawText(label, padX, h * 0.03f + labelSize, labelPaint)

        // 값 (가운데, 큰 노란 숫자)
        fitSize(valuePaint, valueText, h * 0.42f * textScale, w * 0.88f)
        val valueCenterY = h * 0.56f
        val valueBaseline = valueCenterY - (valuePaint.descent() + valuePaint.ascent()) / 2f
        canvas.drawText(valueText, w / 2f, valueBaseline, valuePaint)

        // 단위 (하단 중앙)
        if (unitText.isNotEmpty()) {
            fitSize(unitPaint, unitText, h * 0.165f * textScale, w * 0.88f)
            val unitSize = unitPaint.textSize
            val unitBaseline = h * 0.93f
            canvas.drawText(unitText, w / 2f, unitBaseline - unitSize * 0.15f, unitPaint)
        }
    }
}
