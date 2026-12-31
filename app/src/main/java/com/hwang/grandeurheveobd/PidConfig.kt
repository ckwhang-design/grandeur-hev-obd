package com.hwang.grandeurheveobd

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * PID 소스 1개 = 명령 1개 + 응답 데이터 영역의 한 필드를 읽는 방법.
 *
 * 응답 payload는 서비스 바이트부터 시작한다. 예) "62 01 01 AA BB ..."
 *  - service  = 0x62
 *  - respPid  = "0101"
 *  - offset   = service + respPid 뒤(데이터 영역)에서 읽기 시작할 바이트 위치
 *  - decoder  = u8, s8, u16be, s16be, u16le, s16le, u32be, s32be, f32be, f32le
 *  - 값 = ((raw >> shift) & mask) * scale + bias   (mask = -1 이면 마스크 없음)
 *  - nullWhenZero = true 이면 그 자리의 raw 값이 0x00 일 때 -40 같은 가짜 값 대신
 *    미수신(--)으로 처리한다 (예: 미션오일온도 자리 0x00).
 *  - min / max (v1.4.1, 선택): 계산된 값이 이 범위를 벗어나면 그 소스는 실패(null)로 보고
 *    다음 소스로 폴백한다 (예: 모터온도 7E3 21 02 의 -40..180 °C 범위 검사).
 */
data class PidSource(
    val type: String,
    val header: String?,
    val cmd: String,
    val service: Int,
    val respPid: String,
    val offset: Int,
    val decoder: String,
    val scale: Double,
    val bias: Double,
    val shift: Int,
    val mask: Int,
    val nullWhenZero: Boolean,
    val map: Map<Int, String>,
    val minValue: Double = -Double.MAX_VALUE,
    val maxValue: Double = Double.MAX_VALUE
)

data class MetricDef(
    val id: String,
    val label: String,
    val unit: String,
    val decimals: Int,
    val sources: List<PidSource>
)

data class PidConfig(
    val fuelTankLiters: Double,
    val metrics: List<MetricDef>,
    val diagnostics: List<String>
) {
    fun metric(id: String): MetricDef? = metrics.firstOrNull { it.id == id }

    companion object {
        val SUPPORTED_DECODERS = setOf(
            "u8", "s8", "u16be", "s16be", "u16le", "s16le", "u32be", "s32be", "f32be", "f32le"
        )

        /**
         * 내장 assets/obd_pids.json 을 기본으로 읽고,
         * 1) overrideJson(설정 화면에서 저장한 전체 JSON) 이 있으면 그것을,
         * 2) 없으면 외부 파일 (앱 전용 폴더)/obd_pids.json 이 있으면 그것을 사용한다.
         */
        fun load(context: Context, overrideJson: String?): PidConfig {
            val base = context.assets.open("obd_pids.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (!overrideJson.isNullOrBlank()) {
                try {
                    return parse(overrideJson)
                } catch (e: Exception) {
                    // 형식 오류 시 내장값으로 폴백
                }
            }
            try {
                val dir = context.getExternalFilesDir(null)
                if (dir != null) {
                    val ext = File(dir, "obd_pids.json")
                    if (ext.isFile) {
                        try {
                            return parse(ext.readText(Charsets.UTF_8))
                        } catch (e: Exception) {
                            // 무시하고 내장값 사용
                        }
                    }
                }
            } catch (e: Exception) {
                // 외부 저장소 접근 불가 시 무시
            }
            return parse(base)
        }

        fun parse(json: String): PidConfig {
            val root = JSONObject(json)
            val tank = root.optDouble("fuelTankLiters", 65.0)

            val diag = ArrayList<String>()
            val diagArr = root.optJSONArray("diagnostics")
            if (diagArr != null) {
                for (i in 0 until diagArr.length()) diag.add(diagArr.getString(i))
            }

            val metrics = ArrayList<MetricDef>()
            val metricsArr = root.getJSONArray("metrics")
            for (i in 0 until metricsArr.length()) {
                val m = metricsArr.getJSONObject(i)
                val sources = ArrayList<PidSource>()
                val srcArr = m.optJSONArray("sources")
                if (srcArr != null) {
                    for (j in 0 until srcArr.length()) {
                        val s = srcArr.getJSONObject(j)
                        val map = HashMap<Int, String>()
                        val mapObj = s.optJSONObject("map")
                        if (mapObj != null) {
                            val keys = mapObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val code = k.toIntOrNull()
                                if (code != null) map[code] = mapObj.getString(k)
                            }
                        }
                        val headerRaw = if (s.isNull("header")) "" else s.optString("header", "")
                        val header = headerRaw.trim().ifBlank { null }
                        sources.add(
                            PidSource(
                                type = s.optString("type", "obd").lowercase(Locale.US),
                                header = header,
                                cmd = s.optString("cmd", "").trim(),
                                service = parseHexOrZero(s.optString("service", "")),
                                respPid = s.optString("respPid", "").replace(" ", "").uppercase(Locale.US),
                                offset = s.optInt("offset", 0),
                                decoder = s.optString("decoder", "u8").lowercase(Locale.US),
                                scale = s.optDouble("scale", 1.0),
                                bias = s.optDouble("bias", 0.0),
                                shift = s.optInt("shift", 0),
                                mask = s.optInt("mask", -1),
                                nullWhenZero = s.optBoolean("nullWhenZero", false),
                                map = map,
                                minValue = s.optDouble("min", -Double.MAX_VALUE),
                                maxValue = s.optDouble("max", Double.MAX_VALUE)
                            )
                        )
                    }
                }
                metrics.add(
                    MetricDef(
                        id = m.getString("id"),
                        label = m.optString("label", m.getString("id")),
                        unit = m.optString("unit", ""),
                        decimals = m.optInt("decimals", 1),
                        sources = sources
                    )
                )
            }
            require(metrics.isNotEmpty()) { "metrics가 비어 있습니다" }
            return PidConfig(tank, metrics, diag)
        }

        /**
         * payload(서비스 바이트 포함)에서 이 소스가 읽는 값을 디코딩. 형식이 안 맞으면 null.
         */
        fun decodePayload(src: PidSource, payload: ByteArray): Double? {
            val pidBytes = hexToBytes(src.respPid)
            val prefix = 1 + pidBytes.size
            if (payload.isEmpty()) return null
            if ((payload[0].toInt() and 0xFF) != src.service) return null
            for (i in pidBytes.indices) {
                if (1 + i >= payload.size) return null
                if (payload[1 + i] != pidBytes[i]) return null
            }
            val start = prefix + src.offset
            if (start < 0 || start >= payload.size) return null
            val raw = readRaw(src.decoder, payload, start) ?: return null
            if (src.nullWhenZero && raw == 0.0) return null

            var v = raw
            if (src.mask != -1 || src.shift > 0) {
                val iv = raw.toLong()
                val shifted = iv ushr src.shift
                val masked = if (src.mask == -1) shifted else (shifted and src.mask.toLong())
                v = masked.toDouble()
            }
            v = v * src.scale + src.bias
            if (v.isNaN() || v.isInfinite()) return null
            // v1.4.1: min/max 범위 밖이면 이상치로 보고 null → 다음 소스(폴백)로 넘어간다
            if (v < src.minValue || v > src.maxValue) return null
            return v
        }

        private fun readRaw(decoder: String, b: ByteArray, off: Int): Double? {
            return when (decoder) {
                "u8" -> {
                    if (off >= b.size) null else (b[off].toInt() and 0xFF).toDouble()
                }
                "s8" -> {
                    if (off >= b.size) null else b[off].toDouble()
                }
                "u16be" -> {
                    if (off + 1 >= b.size) return null
                    val u = ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
                    u.toDouble()
                }
                "s16be" -> {
                    if (off + 1 >= b.size) return null
                    val u = ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
                    (if (u >= 0x8000) u - 0x10000 else u).toDouble()
                }
                "u16le" -> {
                    if (off + 1 >= b.size) return null
                    val u = ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
                    u.toDouble()
                }
                "s16le" -> {
                    if (off + 1 >= b.size) return null
                    val u = ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
                    (if (u >= 0x8000) u - 0x10000 else u).toDouble()
                }
                "u32be" -> {
                    if (off + 3 >= b.size) return null
                    val u = ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
                        ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)
                    u.toDouble()
                }
                "s32be" -> {
                    if (off + 3 >= b.size) return null
                    val u = ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
                        ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)
                    (if (u >= 0x80000000L) u - 0x100000000L else u).toDouble()
                }
                "f32be" -> {
                    if (off + 3 >= b.size) return null
                    val bits = ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
                        ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
                    Float.fromBits(bits).toDouble()
                }
                "f32le" -> {
                    if (off + 3 >= b.size) return null
                    val bits = ((b[off + 3].toInt() and 0xFF) shl 24) or ((b[off + 2].toInt() and 0xFF) shl 16) or
                        ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
                    Float.fromBits(bits).toDouble()
                }
                else -> null
            }
        }

        private fun parseHexOrZero(s: String): Int {
            val cleaned = s.replace(" ", "").trim()
            if (cleaned.isEmpty()) return 0
            return try {
                cleaned.toInt(16)
            } catch (e: NumberFormatException) {
                0
            }
        }

        private fun hexToBytes(hex: String): ByteArray {
            val clean = hex.filter { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }
            if (clean.length % 2 != 0) return ByteArray(0)
            val out = ByteArray(clean.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(clean[i * 2], 16)
                val lo = Character.digit(clean[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return ByteArray(0)
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
    }
}
