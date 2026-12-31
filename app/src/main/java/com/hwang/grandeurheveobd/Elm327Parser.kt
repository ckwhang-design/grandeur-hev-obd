package com.hwang.grandeurheveobd

import java.util.Locale

/**
 * ELM327 응답 파서 (순수 Kotlin, Android API 의존 없음).
 *
 * - AT H1(헤더 표시) + AT CAF1(포맷 유지) 응답과 헤더 없는 응답을 모두 처리한다.
 * - ISO-TP(ISO 15765-2) 단일 프레임(0x0N), 첫 프레임(0x1NNN), 연속 프레임(0x2N)을 재조립한다.
 * - 예: "7EC 10 3E 62 01 01 ..." + "7EC 21 ..." + "7EC 22 ..." -> payload "62 01 01 ..." (62바이트)
 */
object Elm327Parser {

    data class IsoMessage(val ecu: Int?, val payload: ByteArray)

    private class Pending(val expected: Int, val data: ArrayList<Byte>)

    private val NON_DATA_PREFIXES = arrayOf(
        "SEARCHING", "BUS INIT", "UNABLE TO CONNECT", "CAN ERROR", "STOPPED",
        "NO DATA", "ERROR", "OK", "?", "AT ", "ELM327", "VOLTAGE", "BUS BUSY"
    )

    /**
     * @param raw ELM327 응답 원문 (프롬프트 '>' 포함 가능)
     * @param requestHeader 요청에 사용한 헤더(예: "7DF", "7E4"). null이면 헤더 필터 없음.
     */
    fun parse(raw: String, requestHeader: String? = null): List<IsoMessage> {
        val out = ArrayList<IsoMessage>()
        val pending = HashMap<String, Pending>()
        val text = raw.uppercase(Locale.US).replace(">", "\n").replace("\r", "\n")
        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (isNonData(line)) continue

            var header: Int? = null
            var body = line
            val firstSpace = line.indexOf(' ')
            val firstToken = if (firstSpace > 0) line.substring(0, firstSpace) else line
            if (firstToken.length == 3 && isHex(firstToken)) {
                header = firstToken.toInt(16)
                body = if (firstSpace > 0) line.substring(firstSpace + 1).trim() else ""
            } else if (firstSpace < 0 && firstToken.length > 3 && isHex(firstToken)) {
                // "7E8101441..." 처럼 공백 없이 붙어 나온 응답
                val h = firstToken.substring(0, 3)
                if (isHex(h)) {
                    header = h.toInt(16)
                    body = firstToken.substring(3)
                }
            }

            val bytes = parseHexBytes(body)
            if (bytes.isEmpty()) continue

            if (header == null) {
                // 헤더가 없으면 ELM이 PCI 바이트를 제거한 응답으로 보고 그대로 payload로 사용
                out.add(IsoMessage(null, bytes))
                continue
            }

            val key = header.toString(16).uppercase(Locale.US)
            val pci = bytes[0].toInt() and 0xFF
            val type = pci ushr 4
            when (type) {
                0 -> {
                    val len = pci and 0x0F
                    if (len <= 0 || bytes.size - 1 < len) continue
                    out.add(IsoMessage(header, bytes.copyOfRange(1, 1 + len)))
                    pending.remove(key)
                }
                1 -> {
                    if (bytes.size < 2) continue
                    val len = ((pci and 0x0F) shl 8) or (bytes[1].toInt() and 0xFF)
                    if (len <= 0) continue
                    val p = Pending(len, ArrayList())
                    for (i in 2 until bytes.size) p.data.add(bytes[i])
                    pending[key] = p
                    if (p.data.size >= len) {
                        out.add(IsoMessage(header, p.data.subList(0, len).toByteArray()))
                        pending.remove(key)
                    }
                }
                2 -> {
                    val p = pending[key] ?: continue
                    for (i in 1 until bytes.size) p.data.add(bytes[i])
                    if (p.data.size >= p.expected) {
                        out.add(IsoMessage(header, p.data.subList(0, p.expected).toByteArray()))
                        pending.remove(key)
                    }
                }
                else -> {
                    // ISO-TP가 아닌 프레임: 서비스 응답 바이트로 시작하면 그대로 사용
                    val b0 = bytes[0].toInt() and 0xFF
                    if (b0 == 0x41 || b0 == 0x61 || b0 == 0x62 || b0 == 0x49 || b0 == 0x7F) {
                        out.add(IsoMessage(header, bytes))
                    }
                }
            }
        }
        return out
    }

    /**
     * 요청 헤더에 대한 응답 ECU 헤더가 맞는지 검사.
     * - 기능 브로드캐스트 7DF -> 7E8~7EF 아무 ECU나 응답 가능
     * - 물리 요청 7E0~7E7 -> 해당 ECU의 응답 헤더 +8 (7E4 -> 7EC)
     */
    fun matchesHeader(requestHeader: String?, ecu: Int?): Boolean {
        if (ecu == null) return true
        val req = parseHeader(requestHeader) ?: return true
        if (req == 0x7DF) return ecu in 0x7E8..0x7EF
        if (req in 0x7E0..0x7E7) return ecu == req + 8
        return ecu == req
    }

    fun parseHeader(header: String?): Int? {
        if (header.isNullOrBlank()) return null
        val cleaned = header.trim().uppercase(Locale.US).removePrefix("0X")
        if (cleaned.isEmpty() || !isHex(cleaned)) return null
        return try {
            cleaned.toInt(16)
        } catch (e: NumberFormatException) {
            null
        }
    }

    /**
     * v1.3.1 기어 디코더 — 실차 확정 매핑 (2026-12-31 실차 사진 R/N/D 순서로 확인: P=0/0, R=7/E, N=6/0, D1=5/1).
     * `7E1 | 22 01 A0` 응답의 pt(= payload에서 "62 01 A0" 3바이트를 뺀 데이터) 기준:
     *  - pt[20] == 0x00 -> "P"
     *  - pt[20] == 0x07 -> "R"
     *  - pt[20] == 0x06 -> "N"
     *  - pt[20] == 0x05 -> pt[21] 1..8 -> "D1".."D8", 그 외(0 포함) -> "D"
     *  - 그 외 미지 값 -> "%X/%X" (M/S 수동모드 등 추후 확인용으로 유지)
     * 기존 pt[17]은 6개 스캔 전부 0x00이라 변하지 않아 P에 고정돼 있었다.
     */
    fun decodeGear(pt20: Int, pt21: Int): String {
        val a = pt20 and 0xFF
        val b = pt21 and 0xFF
        return when (a) {
            0x00 -> "P"
            0x07 -> "R"
            0x06 -> "N"
            0x05 -> if (b in 1..8) "D$b" else "D"
            else -> String.format(Locale.US, "%X/%X", a, b)
        }
    }

    /** `7E1 | 22 01 A0` 응답 payload("62 01 A0" + pt)에서 기어 표시 문자열을 직접 추출한다. 형식이 다르면 null. */
    fun decodeGearPayload(payload: ByteArray): String? {
        if (payload.size <= 3 + 21) return null
        if ((payload[0].toInt() and 0xFF) != 0x62) return null
        if ((payload[1].toInt() and 0xFF) != 0x01 || (payload[2].toInt() and 0xFF) != 0xA0) return null
        return decodeGear(payload[3 + 20].toInt(), payload[3 + 21].toInt())
    }

    fun isHex(s: String): Boolean {
        if (s.isEmpty()) return false
        for (ch in s) {
            if (ch !in '0'..'9' && ch !in 'A'..'F') return false
        }
        return true
    }

    private fun isNonData(line: String): Boolean {
        for (p in NON_DATA_PREFIXES) {
            if (line.startsWith(p)) return true
        }
        for (ch in line) {
            if (ch != ' ' && ch !in '0'..'9' && ch !in 'A'..'F') return true
        }
        return false
    }

    /** 공백/구분자를 무시하고 16진수 두 자리씩 바이트로 변환한다. 홀수면 마지막 한 자리는 버린다. */
    fun parseHexBytes(body: String): ByteArray {
        val hex = StringBuilder()
        for (ch in body) {
            if (ch in '0'..'9' || ch in 'A'..'F') hex.append(ch)
        }
        val n = hex.length / 2
        if (n <= 0) return ByteArray(0)
        val out = ByteArray(n)
        for (i in 0 until n) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 3)
        for (i in bytes.indices) {
            if (i > 0) sb.append(' ')
            sb.append(String.format(Locale.US, "%02X", bytes[i].toInt() and 0xFF))
        }
        return sb.toString()
    }
}
