package com.hwang.grandeurheveobd

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * 차 밖에서 UI/게이지 움직임을 확인하기 위한 데모 데이터 생성기.
 * 실제 PID 통신은 하지 않는다.
 */
object DemoSource {

    private val gears = arrayOf("P", "D1", "D2", "D3", "D4", "D5", "D6")

    fun snapshot(tMs: Long): ObdManager.Snapshot {
        val s = tMs / 1000.0
        val v = HashMap<String, Double>()

        v["batteryVoltage"] = 13.3 + 0.9 * sin(s * 0.15) + 0.08 * sin(s * 1.7)
        v["packCurrent"] = 25.0 + 145.0 * sin(s * 0.6)
        v["packVoltage"] = 265.0 + 11.0 * sin(s * 0.23) + 1.5 * sin(s * 1.1)
        v["coolantTemp"] = 57.0 + 3.0 * sin(s * 0.10)
        v["motorTemp"] = 60.0 + 4.0 * sin(s * 0.13)
        v["atfTemp"] = 49.0 + 3.0 * sin(s * 0.09)
        v["fuelPercent"] = 55.4
        v["gpsAltitude"] = 20.0 + 3.0 * sin(s * 0.05)

        val loadWave = max(0.0, sin(s * 0.3))
        v["motorRpm"] = max(0.0, 2500.0 + 2400.0 * sin(s * 0.6))
        v["engineRpm"] = 800.0 + 2200.0 * loadWave + 120.0 * abs(sin(s * 0.9))
        v["engineLoad"] = (15.0 + 65.0 * loadWave + 4.0 * sin(s * 0.8)).coerceIn(0.0, 100.0)

        val gear = gears[((s / 4.0).toInt()) % gears.size]
        return ObdManager.Snapshot(v, gear)
    }
}
