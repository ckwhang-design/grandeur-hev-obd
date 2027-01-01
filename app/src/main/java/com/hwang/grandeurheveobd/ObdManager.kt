package com.hwang.grandeurheveobd

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Bluetooth Classic SPP(ELM327) 연결·초기화·폴링·진단 스캔을 담당하는 작업 스레드 래퍼.
 */
class ObdManager(
    private val context: Context,
    private val configProvider: () -> PidConfig,
    private val listener: Listener
) {

    interface Listener {
        fun onStatus(status: String, connected: Boolean)
        fun onTelemetry(snapshot: Snapshot)
    }

    data class Snapshot(val values: Map<String, Double>, val gearText: String?)

    data class DeviceInfo(val name: String, val address: String)

    private companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        // v1.4.7: GPS 고도가 이 시간(60초) 안에 들어왔으면 네트워크 고도보다 항상 우선한다
        const val GPS_FRESH_MS = 60_000L
    }

    @Volatile
    var demoMode: Boolean = false

    @Volatile
    private var deviceAddress: String? = null

    @Volatile
    private var reconnectRequested: Boolean = false

    @Volatile
    private var cacheResetRequested: Boolean = false

    // v1.4.6: 화면이 켜져 있는 동안 실시간 GPS 위치를 받아 고도를 갱신한다.
    // v1.4.7: GPS_PROVIDER 고도(항상 우선) + NETWORK_PROVIDER 고도(보조 — GPS가 최근 60초 내 없을 때만 사용)
    @Volatile
    private var latestGpsAltitude: Double? = null

    @Volatile
    private var latestGpsAltitudeAt: Long = 0L

    @Volatile
    private var latestNetworkAltitude: Double? = null

    @Volatile
    private var latestNetworkAltitudeAt: Long = 0L

    // v1.4.9: LocationListener.onStatusChanged / onProviderEnabled / onProviderDisabled 는
    // Android 10(API 29)부터 default 메서드가 되었다. compileSdk 34 로 컴파일하면 이 셋을 비워 둔
    // 구현도 컴파일에 통과하지만, Android 6.0~9.0(API 23~28) 기기에서는 추상 메서드로 남아 있어
    // 프로바이더 상태가 바뀔 때마다(예: GPS 신호 획득/상실, GPS 켜고 끔) 호출 지점에서
    // AbstractMethodError 로 앱이 즉시 강제 종료된다(노트4 주행 중 반복 종료의 원인).
    // → 두 리스너 모두 세 메서드를 명시적으로 구현(빈 본문)해 API 23~28 에서도 안전하게 한다.
    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (loc.hasAltitude()) {
                latestGpsAltitude = loc.altitude
                latestGpsAltitudeAt = System.currentTimeMillis()
            }
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            // 프로바이더 상태 변화(사용 가능/일시 불가 등)는 고도 갱신에 쓰지 않으므로 빈 본문
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        override fun onProviderEnabled(provider: String) {
            // 프로바이더 활성화 이벤트는 고도 갱신에 쓰지 않으므로 빈 본문
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        override fun onProviderDisabled(provider: String) {
            // 프로바이더 비활성화 이벤트는 고도 갱신에 쓰지 않으므로 빈 본문
        }
    }

    private val networkListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (loc.hasAltitude()) {
                latestNetworkAltitude = loc.altitude
                latestNetworkAltitudeAt = System.currentTimeMillis()
            }
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            // 프로바이더 상태 변화(사용 가능/일시 불가 등)는 고도 갱신에 쓰지 않으므로 빈 본문
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        override fun onProviderEnabled(provider: String) {
            // 프로바이더 활성화 이벤트는 고도 갱신에 쓰지 않으므로 빈 본문
        }

        // v1.4.9: API 23~28 에서 추상 메서드 — 구현하지 않으면 AbstractMethodError 로 크래시한다.
        override fun onProviderDisabled(provider: String) {
            // 프로바이더 비활성화 이벤트는 고도 갱신에 쓰지 않으므로 빈 본문
        }
    }

    val isConnected: Boolean
        get() = connected

    private val ioLock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var connected = false

    private var worker: Thread? = null
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var currentHeader: String? = null

    private val activeSource = HashMap<String, Int>()
    private val lastAllFail = HashMap<String, Long>()
    private var lastStatusText: String = ""
    private var lastStatusConnected: Boolean = false

    // ------------------------------------------------------------------ 수명주기

    fun start() {
        if (running) return
        running = true
        val t = Thread({ runLoop() }, "ObdWorker")
        worker = t
        t.start()
    }

    fun stop() {
        running = false
        // 소켓을 먼저 닫아 블로킹 read를 깨운다 (락 대기 없이 즉시 반환)
        try {
            socket?.close()
        } catch (e: Exception) {
            // 무시
        }
        worker?.interrupt()
        worker = null
    }

    fun setDevice(address: String?) {
        deviceAddress = address
        reconnectRequested = true
    }

    fun requestReconnect() {
        reconnectRequested = true
    }

    fun updateDemoMode(on: Boolean) {
        demoMode = on
    }

    fun resetSourceCache() {
        cacheResetRequested = true
    }

    // ------------------------------------------------------------------ 실시간 GPS 고도 (v1.4.6)

    /**
     * 화면이 보이는 동안(Activity onResume)만 GPS_PROVIDER + NETWORK_PROVIDER 실시간 위치를
     * 5초·10 m 간격으로 받는다.
     * v1.4.7: GPS_PROVIDER 는 항상 등록(고도 우선), NETWORK_PROVIDER 는 프로바이더가 활성일 때
     *         병행 등록해 실내 등 GPS 음영 지역에서도 고도를 보강한다(GPS가 최근 60초 내 잡히면
     *         readGpsAltitude() 가 항상 GPS 값을 우선 반환해 네트워크 값으로 덮어쓰지 않음).
     * 위치 권한이 있을 때만 등록하며, 화면이 내려가면 stopGpsUpdates()로 즉시 일괄 해제한다(배터리 소모 0).
     */
    fun startGpsUpdates() {
        try {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            if (isProviderEnabledSafe(lm, LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 10f, gpsListener, Looper.getMainLooper())
            }
            if (isProviderEnabledSafe(lm, LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, networkListener, Looper.getMainLooper())
            }
        } catch (e: SecurityException) {
            // 권한 없음 -> 무시
        } catch (e: Exception) {
            // GPS 비활성 등 -> 기존 getLastKnownLocation 폴백 사용
        }
    }

    /** 프로바이더 존재·활성 여부를 예외 없이 확인한다 (v1.4.7). */
    private fun isProviderEnabledSafe(lm: LocationManager, provider: String): Boolean {
        return try {
            lm.allProviders.contains(provider) && lm.isProviderEnabled(provider)
        } catch (e: Exception) {
            false
        }
    }

    /** v1.4.7: GPS·네트워크 두 리스너를 한 번에 해제한다 (onPause/onDestroy). */
    fun stopGpsUpdates() {
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            try {
                lm.removeUpdates(gpsListener)
            } catch (e: Exception) {
                // 무시
            }
            try {
                lm.removeUpdates(networkListener)
            } catch (e: Exception) {
                // 무시
            }
        } catch (e: Exception) {
            // 무시
        }
    }

    // ------------------------------------------------------------------ 페어링 기기 목록

    fun listPairedDevices(): List<DeviceInfo> {
        val result = ArrayList<DeviceInfo>()
        try {
            val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter = mgr?.adapter ?: return result
            val bonded: Set<BluetoothDevice> = adapter.bondedDevices ?: emptySet()
            for (d in bonded) {
                val name = try {
                    d.name ?: ""
                } catch (e: SecurityException) {
                    ""
                } catch (e: Exception) {
                    ""
                }
                result.add(DeviceInfo(name.ifBlank { "(이름 없음)" }, d.address))
            }
        } catch (e: Exception) {
            // 권한 없음/블루투스 꺼짐 등 -> 빈 목록
        }
        result.sortWith(compareBy({ devicePriority(it.name) }, { it.name }))
        return result
    }

    private fun devicePriority(name: String): Int {
        val n = name.uppercase(Locale.US)
        return when {
            n.contains("VGATE") || n.contains("ICAR") || n.contains("OBD") -> 0
            n.contains("ELM") -> 1
            else -> 2
        }
    }

    // ------------------------------------------------------------------ 작업 스레드 루프

    private fun runLoop() {
        var lastDemoEmit = 0L
        while (running) {
            try {
                if (demoMode) {
                    if (connected) {
                        synchronized(ioLock) { closeQuietly() }
                    }
                    val t = System.currentTimeMillis()
                    if (t - lastDemoEmit >= 150) {
                        lastDemoEmit = t
                        setStatus("데모 모드 (실차 연결 안 함)", false)
                        listener.onTelemetry(DemoSource.snapshot(t))
                    }
                    sleepQuietly(30)
                    continue
                }
                if (reconnectRequested) {
                    reconnectRequested = false
                    synchronized(ioLock) { closeQuietly() }
                }
                if (!connected) {
                    val addr = deviceAddress
                    if (addr.isNullOrEmpty()) {
                        setStatus("설정(⚙)에서 블루투스 기기를 선택한 뒤 [연결]을 누르세요", false)
                        sleepQuietly(800)
                        continue
                    }
                    try {
                        synchronized(ioLock) { connectInternal(addr) }
                    } catch (e: Exception) {
                        setStatus("연결 실패: ${e.message ?: e.javaClass.simpleName} — 3초 후 재시도", false)
                        synchronized(ioLock) { closeQuietly() }
                        sleepQuietly(3000)
                    }
                    continue
                }
                synchronized(ioLock) {
                    if (connected && !demoMode) pollOnce()
                }
                sleepQuietly(30)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!running) break
                setStatus("연결 오류: ${e.message ?: e.javaClass.simpleName} — 재연결 시도", false)
                synchronized(ioLock) { closeQuietly() }
                sleepQuietly(1500)
            }
        }
        synchronized(ioLock) { closeQuietly() }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // ------------------------------------------------------------------ 블루투스 연결 / ELM 초기화

    private fun connectInternal(addr: String) {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = mgr?.adapter ?: throw IOException("블루투스 어댑터 없음")
        if (!adapter.isEnabled) throw IOException("블루투스가 꺼져 있음")
        val device = adapter.getRemoteDevice(addr)
        val devName = try {
            device.name ?: addr
        } catch (e: SecurityException) {
            addr
        } catch (e: Exception) {
            addr
        }
        setStatus("연결 중: $devName", false)
        try {
            adapter.cancelDiscovery()
        } catch (e: Exception) {
            // 무시
        }
        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        socket = s
        s.connect()
        input = s.inputStream
        output = s.outputStream
        connected = true
        initElm()
        setStatus("연결됨: $devName", true)
    }

    private fun initElm() {
        currentHeader = null
        val steps = listOf(
            "AT Z" to 1600,
            "AT E0" to 500,
            "AT L0" to 400,
            "AT S0" to 400,
            "AT H1" to 400,
            "AT SP6" to 600,
            "AT CAF1" to 500,
            "AT ST 64" to 400
        )
        var alive = false
        for ((cmd, timeout) in steps) {
            var r = sendCommandRaw(cmd, timeout)
            if (cmd == "AT Z") {
                Thread.sleep(150)
                if (r.isBlank()) {
                    Thread.sleep(500)
                    r = sendCommandRaw("AT Z", timeout)
                }
                if (r.isNotBlank()) alive = true
            }
        }
        if (!alive) throw IOException("ELM327 무응답 (어댑터 점화/장착 상태 확인)")
        sendCommandRaw("AT SH 7DF", 400)
        currentHeader = "7DF"
        activeSource.clear()
        lastAllFail.clear()
    }

    private fun setHeader(header: String) {
        val h = header.trim().uppercase(Locale.US)
        if (h.isEmpty() || currentHeader == h) return
        sendCommandRaw("AT SH $h", 400)
        currentHeader = h
    }

    /** 명령을 보내고 '>' 프롬프트가 나오거나 timeoutMs 가 지날 때까지 응답을 모은다. */
    private fun sendCommandRaw(cmd: String, timeoutMs: Int): String {
        val out = output ?: throw IOException("연결 안 됨")
        val inp = input ?: throw IOException("연결 안 됨")
        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(1024)
        while (System.currentTimeMillis() < deadline) {
            try {
                val n = inp.read(buf)
                if (n < 0) throw IOException("블루투스 연결 끊김")
                if (n > 0) {
                    sb.append(String(buf, 0, n, Charsets.US_ASCII))
                    if (sb.indexOf(">") >= 0) break
                }
            } catch (e: SocketTimeoutException) {
                // 계속 대기 (deadline 까지)
            }
        }
        return sb.toString().replace(">", "").trim()
    }

    private fun closeQuietly() {
        connected = false
        try {
            input?.close()
        } catch (e: Exception) {
            // 무시
        }
        try {
            output?.close()
        } catch (e: Exception) {
            // 무시
        }
        try {
            socket?.close()
        } catch (e: Exception) {
            // 무시
        }
        input = null
        output = null
        socket = null
        currentHeader = null
        activeSource.clear()
        lastAllFail.clear()
    }

    private fun setStatus(text: String, conn: Boolean) {
        if (text == lastStatusText && conn == lastStatusConnected) return
        lastStatusText = text
        lastStatusConnected = conn
        listener.onStatus(text, conn)
    }

    // ------------------------------------------------------------------ 폴링

    private fun queryOBD(header: String, cmd: String): List<Elm327Parser.IsoMessage> {
        setHeader(header)
        val raw = sendCommandRaw(cmd, 700)
        return Elm327Parser.parse(raw, header)
    }

    private fun queryAtrv(): Double? {
        val raw = sendCommandRaw("AT RV", 600)
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*V").find(raw.uppercase(Locale.US)) ?: return null
        return m.groupValues[1].toDoubleOrNull()
    }

    private fun readGpsAltitude(): Double? {
        // v1.4.6: 실시간 listener 값 우선, 아직 없으면 기존처럼 마지막 알려진 위치로 폴백
        // v1.4.7: GPS 고도가 최근 60초 내 잡혔으면 항상 GPS 우선(네트워크 값으로 덮어쓰지 않음).
        //         GPS가 60초 넘게 없으면 NETWORK_PROVIDER 고도(최근 60초 내)로 보강.
        val nowMs = System.currentTimeMillis()
        val gpsVal = latestGpsAltitude
        if (gpsVal != null && nowMs - latestGpsAltitudeAt <= GPS_FRESH_MS) return gpsVal
        val netVal = latestNetworkAltitude
        if (netVal != null && nowMs - latestNetworkAltitudeAt <= GPS_FRESH_MS) return netVal
        try {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            // 마지막 알려진 위치: GPS → 네트워크 순으로 고도가 있는 것을 사용
            val gpsLoc = try {
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            } catch (e: Exception) {
                null
            }
            if (gpsLoc != null && gpsLoc.hasAltitude()) return gpsLoc.altitude
            val netLoc = try {
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            } catch (e: Exception) {
                null
            }
            if (netLoc != null && netLoc.hasAltitude()) return netLoc.altitude
            return null
        } catch (e: Exception) {
            return null
        }
    }

    private fun pollOnce() {
        if (cacheResetRequested) {
            cacheResetRequested = false
            activeSource.clear()
            lastAllFail.clear()
        }
        val cfg = configProvider()
        val values = HashMap<String, Double>()
        val now = System.currentTimeMillis()
        // 한 폴링 주기에서 같은 (헤더|명령) 응답은 1회만 조회해 여러 항목이 나눠 쓴다.
        // v1.2: packCurrent · packVoltage · availChargeKw · availDischargeKw 는 모두 `7E4 | 21 01` 한 응답에서 나온다
        //       → 가용전력 박스 추가로 늘어나는 통신은 0회.
        // v1.4: socPct(배터리 잔량)도 같은 `7E4 | 21 01` 응답의 p[4] → 추가 통신 0회.
        // v1.4.1: motorTemp 는 1순위 `7E3 | 21 02` → 실패/범위 밖이면 2순위 `7E3 | 21 01`(pm[8]-40).
        // v1.4.2: 1순위 위치를 p[12] u8 ×2(-40..200°C) 로 보정 (v1.4.1 의 p[15] s8 은 -1°C 오독).
        //         한 번 2순위로 폴백되면 activeSource 캐시(아래 order·activeSource)가 2순위를 먼저 조회하므로
        //         21 01 이 성공하는 동안 21 02 를 매 주기 다시 묻지 않는다(헛통신 없음). 재연결·캐시 리셋 시에만 1순위부터 재시도.
        //         두 소스 모두 실패하면 lastAllFail 로 10초 백오프(기존 방식과 동일).
        // v1.3: atfTemp · gearSelector · gearNumber · motorRpm 은 모두 `7E1 | 22 01 A0` 한 응답에서 나온다 → 추가 통신 0회.
        val respCache = HashMap<String, List<Elm327Parser.IsoMessage>>()
        var gearProbeA: Int? = null  // pt[20]
        var gearProbeB: Int? = null  // pt[21]

        for (metric in cfg.metrics) {
            if (metric.sources.isEmpty()) continue
            val active = activeSource[metric.id] ?: 0
            val lastFail = lastAllFail[metric.id]
            if (lastFail != null && lastFail != 0L && now - lastFail < 10000L) {
                // 최근에 모든 소스가 실패한 항목은 10초에 한 번만 재시도
                continue
            }

            val order = ArrayList<Int>()
            if (active in metric.sources.indices) order.add(active)
            for (i in metric.sources.indices) {
                if (i != active) order.add(i)
            }

            var found = false
            for (idx in order) {
                val src = metric.sources[idx]
                val result: Double? = when (src.type) {
                    "atrv" -> queryAtrv()
                    "gps" -> readGpsAltitude()
                    "obd" -> {
                        val header = src.header ?: "7DF"
                        val key = header + "|" + src.cmd
                        val msgs = respCache.getOrPut(key) { queryOBD(header, src.cmd) }
                        decodeSource(src, msgs)
                    }
                    else -> null
                }
                if (result != null) {
                    values[metric.id] = result
                    if (activeSource[metric.id] != idx) activeSource[metric.id] = idx
                    // v1.3: 기어는 미확정 상태에서도 읽히도록 pt[20]·pt[21] 두 값을 그대로 받아 뒤에서 조합한다.
                    if (metric.id == "gearSelector") {
                        gearProbeA = result.toInt()
                    } else if (metric.id == "gearNumber") {
                        gearProbeB = result.toInt()
                    }
                    found = true
                    break
                }
            }
            if (found) {
                lastAllFail.remove(metric.id)
            } else {
                lastAllFail[metric.id] = now
            }
        }

        val ga = gearProbeA
        val gb = gearProbeB
        // P/R/N/D 확정 전에는 짧은 16진 코드(7/E, 5/1)로 보여 준다 (실차 학습용).
        val gearText = if (ga != null && gb != null) Elm327Parser.decodeGear(ga, gb) else null
        listener.onTelemetry(Snapshot(values, gearText))
    }

    private fun decodeSource(src: PidSource, msgs: List<Elm327Parser.IsoMessage>): Double? {
        val header = src.header ?: "7DF"
        // 기능 브로드캐스트(7DF) 응답은 여러 ECU가 답할 수 있으므로 엔진 ECU(7E8)를 우선 사용
        // (v1.4.1: min/max 범위 검사는 PidConfig.decodePayload 안에서 null 을 돌려주므로,
        //  여기서 null 이면 pollOnce 가 sources 순서대로 다음 소스(예: motorTemp 21 01 폴백)를 시도한다)
        var fallback: Double? = null
        for (m in msgs) {
            if (!Elm327Parser.matchesHeader(header, m.ecu)) continue
            val v = PidConfig.decodePayload(src, m.payload) ?: continue
            if (m.ecu == 0x7E8 || header != "7DF") return v
            if (fallback == null) fallback = v
        }
        return fallback
    }

    // ------------------------------------------------------------------ RAW 진단 스캔

    /**
     * 설정의 diagnostics 목록을 순서대로 실행하고 명령별 원시 응답을 텍스트로 반환한다.
     * 스캔 중에는 ioLock을 잡고 있어 일반 폴링은 잠시 멈춘다.
     */
    fun runDiagnosticScan(progress: (Int, Int, String) -> Unit): String {
        if (!isConnected) {
            return "어댑터에 연결되어 있지 않습니다.\n설정에서 블루투스 기기를 연결한 뒤 다시 시도하세요.\n(데모 모드에서는 스캔할 수 없습니다.)"
        }
        synchronized(ioLock) {
            if (!isConnected) return "연결이 끊겼습니다. 다시 연결한 뒤 시도하세요."
            val cfg = configProvider()
            val cmds = cfg.diagnostics
            val sb = StringBuilder()
            sb.append("Grandeur HEV OBD RAW 진단 스캔\n")
            sb.append("시각: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append("\n")
            sb.append("명령 수: ").append(cmds.size).append("\n\n")
            var idx = 0
            for (spec in cmds) {
                idx++
                val bar = spec.indexOf('|')
                val header = if (bar > 0) spec.substring(0, bar).trim() else null
                val cmd = if (bar > 0) spec.substring(bar + 1).trim() else spec.trim()
                var raw: String
                try {
                    if (header != null) setHeader(header)
                    raw = sendCommandRaw(cmd, 900)
                } catch (e: Exception) {
                    raw = "ERROR: " + (e.message ?: e.javaClass.simpleName)
                }
                sb.append("[").append(idx).append("/").append(cmds.size).append("] ")
                if (header != null) sb.append(header).append(" | ")
                sb.append(cmd).append("\n")
                sb.append(displayRaw(raw)).append("\n\n")
                progress(idx, cmds.size, sb.toString())
            }
            try {
                setHeader("7DF")
            } catch (e: Exception) {
                // 무시
            }
            sb.append("--- 스캔 끝 ---\n")
            return sb.toString()
        }
    }

    private fun displayRaw(raw: String): String {
        val lines = raw.replace("\r", "\n").split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return "    (응답 없음 / 타임아웃)"
        return lines.joinToString("\n") { "    $it" }
    }
}
