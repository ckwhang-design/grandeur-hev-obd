package com.hwang.grandeurheveobd

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        const val REQ_PERMISSIONS = 1001
        const val PREFS = "grandeur_obd"
        const val KEY_POWER_AUTO = "power_auto"

        /**
         * v1.4.5: 앱이 화면 밝기를 강제하지 않는다 — WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE(-1.0f) 이면
         * 창 밝기 지정이 해제되어 폰 시스템(자동 밝기/조도 센서) 설정을 그대로 따른다.
         * (v1.4.2 부터의 60% 고정 밝기는 밤에 눈부셔 v1.4.5 에서 폐지)
         */

        /** v1.4.5: 설정 밝기 슬라이더가 폰 자동 밝기 상태에서 보여 주는 시작 위치(%, 임시 조절 전). */
        const val BRIGHTNESS_SEEK_DEFAULT = 50

        @Volatile
        private var instance: MainActivity? = null

        /** PowerReceiver(정적)에서 실행 중인 화면을 종료할 때 호출 (v1.3). */
        fun requestStopFromPower() {
            val activity = instance ?: return
            activity.runOnUiThread { activity.finishFromPower() }
        }
    }

    private lateinit var prefs: SharedPreferences

    private lateinit var graphVoltage: LineGraphView
    private lateinit var gaugeCurrent: GaugeView
    private lateinit var gaugeVoltage: GaugeView
    private lateinit var boxSoc: SocBoxView
    private lateinit var tileCoolant: TileView
    private lateinit var tileMotorTemp: TileView
    private lateinit var tileAtfTemp: TileView
    private lateinit var tileFuel: TileView
    private lateinit var tileGps: TileView
    private lateinit var tileGear: TileView
    private lateinit var cardMotorRpm: BigCardView
    private lateinit var cardEngineRpm: BigCardView
    private lateinit var cardEngineLoad: BigCardView
    private lateinit var btnSettings: ImageButton

    private var manager: ObdManager? = null
    private var managerStarted = false

    private lateinit var config: PidConfig
    private var overrideJson: String = ""
    private var fuelTankL: Double = 65.0
    private var textScaleValue: Float = 1f
    private var brightnessValue: Float = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

    private val uiHandler = Handler(Looper.getMainLooper())

    private var connectionStatus: String = "대기 중"
    private var connectionConnected: Boolean = false

    private var devices: List<ObdManager.DeviceInfo> = emptyList()
    private var settingsDialog: AlertDialog? = null
    private var dlgStatus: TextView? = null

    /** v1.3: 앱 실행 중 USB 전원 분리를 받아 종료 (Android 8+ 정적 리시버 제한 보완). */
    private val powerDisconnectReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_POWER_DISCONNECTED) return
            if (!prefs.getBoolean(KEY_POWER_AUTO, true)) return
            finishFromPower()
        }
    }

    private val managerListener = object : ObdManager.Listener {
        override fun onStatus(status: String, connected: Boolean) {
            uiHandler.post { onObdStatus(status, connected) }
        }

        override fun onTelemetry(snapshot: ObdManager.Snapshot) {
            uiHandler.post { render(snapshot) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        enterImmersive()

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        overrideJson = prefs.getString("pid_override_json", "") ?: ""
        config = PidConfig.load(this, overrideJson)
        fuelTankL = if (prefs.contains("fuel_tank_l")) {
            prefs.getFloat("fuel_tank_l", 65f).toDouble()
        } else {
            config.fuelTankLiters
        }
        textScaleValue = prefs.getFloat("text_scale", 1.0f)
        // v1.4.5: 앱이 밝기를 강제하지 않고 폰 시스템(자동 밝기) 설정을 따른다 — 이전 판의 저장값(prefs "brightness")은 사용하지 않는다.
        brightnessValue = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

        bindViews()
        setupLabels()
        applyTextScale()
        applySystemBrightness()

        val mgr = ObdManager(this, { config }, managerListener)
        manager = mgr
        mgr.demoMode = prefs.getBoolean("demo_mode", false)
        val savedAddr = prefs.getString("device_address", "") ?: ""
        if (savedAddr.isNotBlank()) mgr.setDevice(savedAddr)

        btnSettings.setOnClickListener { showSettingsDialog() }

        instance = this
        registerPowerReceiver()

        ensurePermissionsAndStart()
    }

    // ------------------------------------------------------------------ 전원(USB) 자동 실행/종료 (v1.3)

    private fun registerPowerReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(powerDisconnectReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(powerDisconnectReceiver, filter)
            }
        } catch (e: Exception) {
            // 동적 리시버 등록 실패해도 앱 동작은 계속
        }
    }

    private fun finishFromPower() {
        if (isFinishing || isDestroyed) return
        try {
            finishAndRemoveTask()
        } catch (e: Exception) {
            finish()
        }
    }

    private fun bindViews() {
        graphVoltage = findViewById(R.id.graphVoltage)
        gaugeCurrent = findViewById(R.id.gaugeCurrent)
        gaugeVoltage = findViewById(R.id.gaugeVoltage)
        boxSoc = findViewById(R.id.boxSoc)
        tileCoolant = findViewById(R.id.tileCoolant)
        tileMotorTemp = findViewById(R.id.tileMotorTemp)
        tileAtfTemp = findViewById(R.id.tileAtfTemp)
        tileFuel = findViewById(R.id.tileFuel)
        tileGps = findViewById(R.id.tileGps)
        tileGear = findViewById(R.id.tileGear)
        cardMotorRpm = findViewById(R.id.cardMotorRpm)
        cardEngineRpm = findViewById(R.id.cardEngineRpm)
        cardEngineLoad = findViewById(R.id.cardEngineLoad)
        btnSettings = findViewById(R.id.btnSettings)
    }

    private fun setupLabels() {
        graphVoltage.setupTitle("배터리 전압 ", " V")
        graphVoltage.setValueText("--")
        // v1.4.8: 정중앙 0 A 완전 대칭(-170 ~ +170 A) — 주 눈금 -170·-85·0·85·170
        gaugeCurrent.setup("배터리팩 전류", "A", -170.0, 170.0, 1, 1)
        // v1.4.7: 실차 피크 295.8 V 가 게이지 안에 들어오도록 범위를 240 ~ 300 V 로 확대 (눈금 240·255·270·285·300)
        gaugeVoltage.setup("배터리팩 전압", "V", 240.0, 300.0, 0, 1)
        // v1.2: 가용전력 박스(→ v1.4 배터리 잔량 박스)가 두 게이지 경계선 아래쪽을 덮으므로 피크 글씨를 바깥쪽으로 밀어 겹침을 없앤다
        gaugeCurrent.peakAlign = Paint.Align.LEFT
        gaugeVoltage.peakAlign = Paint.Align.RIGHT
        boxSoc.setSoc(null)
        tileCoolant.setup("냉각수온도", "°C")
        tileMotorTemp.setup("모터온도", "°C")
        tileAtfTemp.setup("미션오일온도", "°C")
        tileFuel.setup("연료잔량", "L")
        tileGps.setup("GPS 고도", "m")
        tileGear.setup("기어단수", "")
        cardMotorRpm.setup("모터회전수", "RPM")
        cardEngineRpm.setup("엔진회전수", "RPM")
        cardEngineLoad.setup("엔진부하", "%")
    }

    private fun applyTextScale() {
        graphVoltage.textScale = textScaleValue
        gaugeCurrent.textScale = textScaleValue
        gaugeVoltage.textScale = textScaleValue
        boxSoc.textScale = textScaleValue
        tileCoolant.textScale = textScaleValue
        tileMotorTemp.textScale = textScaleValue
        tileAtfTemp.textScale = textScaleValue
        tileFuel.textScale = textScaleValue
        tileGps.textScale = textScaleValue
        tileGear.textScale = textScaleValue
        cardMotorRpm.textScale = textScaleValue
        cardEngineRpm.textScale = textScaleValue
        cardEngineLoad.textScale = textScaleValue
    }

    private fun applyBrightness(b: Float) {
        val lp = window.attributes
        lp.screenBrightness = b.coerceIn(0.05f, 1f)
        window.attributes = lp
    }

    /**
     * v1.4.5: 앱 실행 중 화면 밝기를 강제하지 않고 폰 시스템(자동 밝기/조도 센서) 설정을 그대로 따른다.
     * window.attributes.screenBrightness = BRIGHTNESS_OVERRIDE_NONE(-1.0f) 이면 창 밝기 지정이 해제되어
     * 폰의 자동 밝기/수동 밝기 설정을 그대로 따른다 (Settings.System 은 건드리지 않음).
     */
    private fun applySystemBrightness() {
        brightnessValue = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    override fun onResume() {
        super.onResume()
        // v1.4.5: 다른 앱을 다녀와도 폰 시스템(자동 밝기) 설정을 그대로 따른다
        applySystemBrightness()
        // v1.4.6: 화면이 보이는 동안 실시간 GPS 고도 갱신 시작
        manager?.startGpsUpdates()
    }

    override fun onPause() {
        super.onPause()
        // v1.4.6: 화면이 내려가면 GPS 수신기를 즉시 꺼 배터리 소모를 없앤다
        manager?.stopGpsUpdates()
    }

    private fun enterImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val controller = window.insetsController
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    // ------------------------------------------------------------------ 권한

    private fun ensurePermissionsAndStart() {
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            startManagerOnce()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) startManagerOnce()
    }

    private fun startManagerOnce() {
        if (!managerStarted) {
            managerStarted = true
            manager?.start()
        }
    }

    // ------------------------------------------------------------------ 텔레메트리 표시

    private fun fmt(x: Double, d: Int): String {
        val threshold = 0.5 * Math.pow(10.0, -d.toDouble())
        val y = if (Math.abs(x) < threshold) 0.0 else x
        return String.format(Locale.US, "%.${d}f", y)
    }

    private fun fmtOrDash(x: Double?, d: Int): String = if (x == null) "--" else fmt(x, d)

    private fun render(s: ObdManager.Snapshot) {
        val v = s.values
        val now = System.currentTimeMillis()

        val bv = v["batteryVoltage"]
        if (bv != null) {
            graphVoltage.addValue(now, bv)
            graphVoltage.setValueText(fmt(bv, 1))
        } else {
            graphVoltage.setValueText("--")
        }

        gaugeCurrent.setValue(v["packCurrent"])
        gaugeVoltage.setValue(v["packVoltage"])
        boxSoc.setSoc(v["socPct"])

        tileCoolant.setValue(fmtOrDash(v["coolantTemp"], 1))
        tileMotorTemp.setValue(fmtOrDash(v["motorTemp"], 1))
        tileAtfTemp.setValue(fmtOrDash(v["atfTemp"], 1))

        val fuelPct = v["fuelPercent"]
        if (fuelPct != null) {
            tileFuel.setValue(fmt(fuelPct / 100.0 * fuelTankL, 0))
        } else {
            tileFuel.setValue("--")
        }
        tileGps.setValue(fmtOrDash(v["gpsAltitude"], 0))
        tileGear.setValue(s.gearText ?: "--")

        cardMotorRpm.setValue(fmtOrDash(v["motorRpm"], 0))
        cardEngineRpm.setValue(fmtOrDash(v["engineRpm"], 0))
        cardEngineLoad.setValue(fmtOrDash(v["engineLoad"], 0))
    }

    private fun onObdStatus(status: String, connected: Boolean) {
        connectionStatus = status
        connectionConnected = connected
        btnSettings.setColorFilter(if (connected) 0xFF66BB6A.toInt() else 0xFF90A4AE.toInt())
        dlgStatus?.text = "상태: $status"
    }

    // ------------------------------------------------------------------ 설정 다이얼로그

    private fun showSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val spinner = view.findViewById<Spinner>(R.id.spinnerDevices)
        val tvStatus = view.findViewById<TextView>(R.id.tvConnStatus)
        val cbDemo = view.findViewById<CheckBox>(R.id.cbDemo)
        val cbPowerAuto = view.findViewById<CheckBox>(R.id.cbPowerAuto)
        val etTank = view.findViewById<EditText>(R.id.etTank)
        val sbScale = view.findViewById<SeekBar>(R.id.sbTextScale)
        val sbBright = view.findViewById<SeekBar>(R.id.sbBrightness)
        val tvScaleLabel = view.findViewById<TextView>(R.id.tvScaleLabel)
        val tvBrightLabel = view.findViewById<TextView>(R.id.tvBrightLabel)

        dlgStatus = tvStatus
        tvStatus.text = "상태: $connectionStatus"

        reloadDevices(spinner)

        etTank.setText(fmt(fuelTankL, if (fuelTankL == Math.floor(fuelTankL)) 0 else 1))

        cbDemo.isChecked = manager?.demoMode ?: false
        cbDemo.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("demo_mode", checked).apply()
            manager?.updateDemoMode(checked)
        }

        // v1.3: USB 전원 연결 시 자동 실행 / 분리 시 자동 종료 (기본 ON)
        cbPowerAuto.isChecked = prefs.getBoolean(KEY_POWER_AUTO, true)
        cbPowerAuto.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_POWER_AUTO, checked).apply()
        }

        val scalePercent = (textScaleValue * 100f).toInt().coerceIn(50, 150)
        sbScale.progress = scalePercent - 50
        tvScaleLabel.text = "글씨 배율: ${scalePercent}%"
        sbScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                textScaleValue = (50 + progress) / 100f
                tvScaleLabel.text = "글씨 배율: ${50 + progress}%"
                prefs.edit().putFloat("text_scale", textScaleValue).apply()
                applyTextScale()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        if (brightnessValue < 0f) {
            // v1.4.5: 기본은 폰 자동/시스템 설정 따름. 슬라이더는 임시 조절용 시작 위치만 보여 주고 적용하지 않는다.
            sbBright.progress = BRIGHTNESS_SEEK_DEFAULT - 10
            tvBrightLabel.text = "화면 밝기: 폰 자동/시스템 설정 따름"
        } else {
            val brightPercent = (brightnessValue * 100f).toInt().coerceIn(10, 100)
            sbBright.progress = brightPercent - 10
            tvBrightLabel.text = "화면 밝기: ${brightPercent}% (임시 조절 · 복귀 시 폰 자동)"
        }
        sbBright.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // v1.4.5: 슬라이더로 조절한 값은 임시로만 적용되고 저장하지 않는다 (복귀/재시작 시 폰 시스템 밝기 자동).
                brightnessValue = (10 + progress) / 100f
                tvBrightLabel.text = "화면 밝기: ${10 + progress}% (임시 조절 · 복귀 시 폰 자동)"
                applyBrightness(brightnessValue)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val dialog = AlertDialog.Builder(this).setView(view).create()
        settingsDialog = dialog

        view.findViewById<Button>(R.id.btnRefresh).setOnClickListener { reloadDevices(spinner) }

        view.findViewById<Button>(R.id.btnConnect).setOnClickListener {
            val pos = spinner.selectedItemPosition
            if (pos < 0 || pos >= devices.size) {
                Toast.makeText(this, "페어링된 블루투스 기기가 없습니다.\n휴대폰 설정에서 Vgate 어댑터를 먼저 페어링하세요.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val d = devices[pos]
            prefs.edit().putString("device_address", d.address).apply()
            if (cbDemo.isChecked) cbDemo.isChecked = false
            manager?.demoMode = false
            manager?.setDevice(d.address)
            Toast.makeText(this, "${d.name} 연결 시도", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnDisconnect).setOnClickListener {
            manager?.setDevice(null)
            Toast.makeText(this, "연결 해제", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnResetPeaks).setOnClickListener {
            gaugeCurrent.resetPeaks()
            gaugeVoltage.resetPeaks()
            Toast.makeText(this, "피크(최고/최저)를 리셋했습니다.", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnSaveTank).setOnClickListener {
            val value = etTank.text.toString().trim().toDoubleOrNull()
            if (value == null || value < 20.0 || value > 150.0) {
                Toast.makeText(this, "연료 탱크 용량은 20~150 사이 숫자로 입력하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fuelTankL = value
            prefs.edit().putFloat("fuel_tank_l", value.toFloat()).apply()
            Toast.makeText(this, "연료 탱크 용량 ${fmt(value, 1)} L 저장", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnPidJson).setOnClickListener { showPidDialog() }

        view.findViewById<Button>(R.id.btnDiag).setOnClickListener {
            dialog.dismiss()
            showDiagnosticsDialog()
        }

        view.findViewById<Button>(R.id.btnClose).setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener {
            dlgStatus = null
            settingsDialog = null
        }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.72).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun reloadDevices(spinner: Spinner) {
        devices = manager?.listPairedDevices() ?: emptyList()
        val names = if (devices.isEmpty()) {
            listOf("(페어링된 기기가 없습니다)")
        } else {
            devices.map { "${it.name}  [${it.address}]" }
        }
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        val saved = prefs.getString("device_address", "") ?: ""
        val idx = devices.indexOfFirst { it.address == saved }
        if (idx >= 0) spinner.setSelection(idx)
    }

    // ------------------------------------------------------------------ 커스텀 PID JSON

    private fun showPidDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_pid, null)
        val et = view.findViewById<EditText>(R.id.etPidJson)
        et.setText(overrideJson)
        val dialog = AlertDialog.Builder(this).setView(view).create()

        view.findViewById<Button>(R.id.btnPidApply).setOnClickListener {
            val text = et.text.toString().trim()
            if (text.isEmpty()) {
                overrideJson = ""
                prefs.edit().putString("pid_override_json", "").apply()
                config = PidConfig.load(this, "")
                manager?.resetSourceCache()
                Toast.makeText(this, "기본 내장 obd_pids.json 사용", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                return@setOnClickListener
            }
            try {
                val parsed = PidConfig.parse(text)
                config = parsed
                overrideJson = text
                prefs.edit().putString("pid_override_json", text).apply()
                manager?.resetSourceCache()
                Toast.makeText(this, "적용됨: ${parsed.metrics.size}개 항목", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } catch (e: Exception) {
                Toast.makeText(this, "JSON 오류: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }

        view.findViewById<Button>(R.id.btnPidBase).setOnClickListener {
            try {
                val base = assets.open("obd_pids.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                et.setText(base)
            } catch (e: Exception) {
                Toast.makeText(this, "내장 JSON을 읽지 못했습니다: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<Button>(R.id.btnPidFile).setOnClickListener {
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                val f = File(dir, "obd_pids.json")
                if (!f.isFile) {
                    Toast.makeText(this, "외부 파일이 없습니다:\n${f.absolutePath}", Toast.LENGTH_LONG).show()
                } else {
                    et.setText(f.readText(Charsets.UTF_8))
                    Toast.makeText(this, "외부 파일을 불러왔습니다. [적용]을 누르세요.", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "외부 파일 오류: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<Button>(R.id.btnPidClose).setOnClickListener { dialog.dismiss() }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.86).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    // ------------------------------------------------------------------ RAW 진단 스캔

    private fun showDiagnosticsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_diagnostics, null)
        val tvStatus = view.findViewById<TextView>(R.id.tvDiagStatus)
        val tvText = view.findViewById<TextView>(R.id.tvDiagText)
        val btnRescan = view.findViewById<Button>(R.id.btnDiagRescan)
        val dialog = AlertDialog.Builder(this).setView(view).create()

        btnRescan.setOnClickListener { startScan(tvStatus, tvText, btnRescan) }

        view.findViewById<Button>(R.id.btnDiagCopy).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null && tvText.text.isNotEmpty()) {
                cm.setPrimaryClip(ClipData.newPlainText("OBD RAW SCAN", tvText.text.toString()))
                Toast.makeText(this, "클립보드에 복사했습니다.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "복사할 내용이 없습니다.", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<Button>(R.id.btnDiagSave).setOnClickListener {
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                val name = "obd_scan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".txt"
                val f = File(dir, name)
                f.writeText(tvText.text.toString(), Charsets.UTF_8)
                Toast.makeText(this, "저장됨:\n${f.absolutePath}", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "저장 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<Button>(R.id.btnDiagClose).setOnClickListener { dialog.dismiss() }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.95).toInt(),
            (resources.displayMetrics.heightPixels * 0.92).toInt()
        )
        startScan(tvStatus, tvText, btnRescan)
    }

    private fun startScan(tvStatus: TextView, tvText: TextView, btnRescan: Button) {
        val mgr = manager ?: return
        btnRescan.isEnabled = false
        tvText.text = ""
        tvStatus.text = "스캔 준비 중..."
        Thread({
            val result = mgr.runDiagnosticScan { done, total, partial ->
                uiHandler.post {
                    tvText.text = partial
                    tvStatus.text = "스캔 중... $done / $total"
                }
            }
            uiHandler.post {
                tvText.text = result
                tvStatus.text = "스캔 완료 — [클립보드 복사] 또는 [파일 저장]으로 PC에 옮겨 확인"
                btnRescan.isEnabled = true
            }
        }, "ObdDiagScan").start()
    }

    override fun onDestroy() {
        try {
            settingsDialog?.dismiss()
        } catch (e: Exception) {
            // 무시
        }
        try {
            unregisterReceiver(powerDisconnectReceiver)
        } catch (e: Exception) {
            // 무시
        }
        if (instance === this) instance = null
        uiHandler.removeCallbacksAndMessages(null)
        manager?.stopGpsUpdates()
        manager?.stop()
        super.onDestroy()
    }
}
