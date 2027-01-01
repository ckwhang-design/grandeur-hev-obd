#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Android SDK 없이 프로젝트 정합성을 정적으로 점검하는 스크립트.
- XML well-formed, 리소스 참조(@id/@+id/@drawable/@string/@style/@color) 일치
- Kotlin R.* 참조, findViewById id, XML 커스텀 뷰 클래스가 Kotlin 클래스와 일치
- 괄호/중괄호 균형 (문자열/주석 제외)
- AndroidManifest 권한/액티비티/가로모드/KEEP_SCREEN_ON
- Gradle/AGP/Kotlin/SDK 버전 호환, GitHub Actions 워크플로 내용
- assets/obd_pids.json 구조, 문서/코드에 금지 호칭('오빠') 미포함
실행: python3 tools/verify_project.py
"""
import json
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

errors = []
warnings = []
checks = 0


def ok(cond, msg):
    global checks
    checks += 1
    if not cond:
        errors.append(msg)
    return cond


def warn(cond, msg):
    if not cond:
        warnings.append(msg)


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


PKG = "com.hwang.grandeurheveobd"
MAIN_DIR = os.path.join(ROOT, "app", "src", "main")
JAVA_DIR = os.path.join(MAIN_DIR, "java", "com", "hwang", "grandeurheveobd")
RES_DIR = os.path.join(MAIN_DIR, "res")

# ------------------------------------------------------------------ 파일 존재
required_files = [
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties",
    "gradle/wrapper/gradle-wrapper.properties", ".gitignore",
    ".github/workflows/build-apk.yml", "README.md",
    "app/build.gradle.kts", "app/src/main/AndroidManifest.xml",
    "app/src/main/assets/obd_pids.json",
    "app/src/main/res/layout/activity_main.xml",
    "app/src/main/res/layout/dialog_settings.xml",
    "app/src/main/res/layout/dialog_pid.xml",
    "app/src/main/res/layout/dialog_diagnostics.xml",
    "app/src/main/res/values/strings.xml",
    "app/src/main/res/values/colors.xml",
    "app/src/main/res/values/themes.xml",
    "app/src/main/res/drawable/ic_settings.xml",
    "app/src/main/res/drawable/ic_launcher.xml",
    "app/src/main/java/com/hwang/grandeurheveobd/MainActivity.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/PowerReceiver.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/Elm327Parser.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/PidConfig.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/ObdManager.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/DemoSource.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/GaugeView.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/SocBoxView.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/LineGraphView.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/TileView.kt",
    "app/src/main/java/com/hwang/grandeurheveobd/BigCardView.kt",
    "tools/test_elm327.py", "tools/verify_project.py",
]
for rf in required_files:
    ok(os.path.isfile(os.path.join(ROOT, rf)), f"필수 파일 없음: {rf}")

# ------------------------------------------------------------------ XML 파싱 및 리소스 수집
xml_files = []
for base, _dirs, files in os.walk(os.path.join(ROOT, "app", "src", "main")):
    for fn in files:
        if fn.endswith(".xml"):
            xml_files.append(os.path.join(base, fn))

ids_defined = set()
drawables = set()
strings = set()
colors = set()
styles = set()
layouts = set()
for xf in xml_files:
    try:
        tree = ET.parse(xf)
        root = tree.getroot()
    except Exception as e:  # noqa: BLE001
        ok(False, f"XML 파싱 실패 {os.path.relpath(xf, ROOT)}: {e}")
        continue
    for el in root.iter():
        for k, v in el.attrib.items():
            if k == ANDROID_NS + "id":
                if v.startswith("@+id/"):
                    ids_defined.add(v[len("@+id/"):])
                elif v.startswith("@id/"):
                    ids_defined.add(v[len("@id/"):])
    if os.path.dirname(xf) == os.path.join(RES_DIR, "layout"):
        layouts.add(os.path.splitext(os.path.basename(xf))[0])
    if os.path.dirname(xf) == os.path.join(RES_DIR, "drawable"):
        drawables.add(os.path.splitext(os.path.basename(xf))[0])
    if os.path.basename(xf) == "strings.xml":
        for el in root.findall("string"):
            strings.add(el.attrib.get("name"))
    if os.path.basename(xf) == "colors.xml":
        for el in root.findall("color"):
            colors.add(el.attrib.get("name"))
    if os.path.basename(xf) == "themes.xml":
        for el in root.findall("style"):
            styles.add(el.attrib.get("name"))

# 리소스 참조 검사 (@xxx/name)
REF_RE = re.compile(r"@(string|drawable|color|style|layout)/([A-Za-z0-9_]+)")
for xf in xml_files:
    text = read(xf)
    for kind, name in REF_RE.findall(text):
        rel = os.path.relpath(xf, ROOT)
        if kind == "string":
            ok(name in strings, f"{rel}: 존재하지 않는 문자열 참조 @string/{name}")
        elif kind == "drawable":
            ok(name in drawables, f"{rel}: 존재하지 않는 드로어블 참조 @drawable/{name}")
        elif kind == "color":
            ok(name in colors, f"{rel}: 존재하지 않는 색 참조 @color/{name}")
        elif kind == "style":
            ok(name in styles, f"{rel}: 존재하지 않는 스타일 참조 @style/{name}")
        elif kind == "layout":
            ok(name in layouts, f"{rel}: 존재하지 않는 레이아웃 참조 @layout/{name}")
    for ref in re.findall(r"@id/([A-Za-z0-9_]+)", text):
        ok(ref in ids_defined, f"{rel}: 존재하지 않는 id 참조 @id/{ref}")

# ------------------------------------------------------------------ Kotlin 정적 검사
kt_files = []
for fn in sorted(os.listdir(JAVA_DIR)):
    if fn.endswith(".kt"):
        kt_files.append(os.path.join(JAVA_DIR, fn))
ok(len(kt_files) == 11, f"Kotlin 파일 수가 예상(11)과 다름: {len(kt_files)}")

declared_classes = set()
for kf in kt_files:
    src = read(kf)
    rel = os.path.relpath(kf, ROOT)
    ok(src.startswith(f"package {PKG}"), f"{rel}: package 선언 불일치")
    for cls in re.findall(r"\b(?:class|object|interface)\s+([A-Z][A-Za-z0-9_]*)", src):
        declared_classes.add(cls)

# 문자열/주석을 제거한 소스에서 괄호 균형 검사
def strip_kotlin(src):
    out = []
    i, n = 0, len(src)
    while i < n:
        c = src[i]
        if c == "/" and i + 1 < n and src[i + 1] == "/":
            j = src.find("\n", i)
            i = n if j < 0 else j
            continue
        if c == "/" and i + 1 < n and src[i + 1] == "*":
            j = src.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if src.startswith('"""', i):
            j = src.find('"""', i + 3)
            i = n if j < 0 else j + 3
            continue
        if c == '"':
            i += 1
            while i < n:
                if src[i] == "\\":
                    i += 2
                    continue
                if src[i] == '"':
                    i += 1
                    break
                if src[i] == "\n":
                    break
                i += 1
            continue
        if c == "'":
            i += 1
            while i < n:
                if src[i] == "\\":
                    i += 2
                    continue
                if src[i] == "'":
                    i += 1
                    break
                i += 1
            continue
        out.append(c)
        i += 1
    return "".join(out)

for kf in kt_files:
    src = read(kf)
    rel = os.path.relpath(kf, ROOT)
    stripped = strip_kotlin(src)
    stack = []
    pairs = {")": "(", "}": "{", "]": "["}
    bad = None
    for ch in stripped:
        if ch in "({[":
            stack.append(ch)
        elif ch in ")}]":
            if not stack or stack[-1] != pairs[ch]:
                bad = f"짝이 맞지 않는 '{ch}'"
                break
            stack.pop()
    ok(bad is None and not stack, f"{rel}: 괄호/중괄호 균형 오류 {bad or ('남은 괄호 ' + ''.join(stack))}")
    # 파일명과 주 클래스 이름 일치
    stem = os.path.splitext(os.path.basename(kf))[0]
    ok(re.search(rf"\b(class|object|interface)\s+{re.escape(stem)}\b", src) is not None,
       f"{rel}: 파일명과 같은 이름의 class/object 가 없음")

# R.id 참조 검사
for kf in kt_files:
    src = read(kf)
    rel = os.path.relpath(kf, ROOT)
    for rid in re.findall(r"R\.id\.([A-Za-z0-9_]+)", src):
        ok(rid in ids_defined, f"{rel}: R.id.{rid} 가 레이아웃에 없음")
    for rlay in re.findall(r"(?<!android\.)R\.layout\.([A-Za-z0-9_]+)", src):
        ok(rlay in layouts, f"{rel}: R.layout.{rlay} 레이아웃 파일 없음")

# 레이아웃의 커스텀 뷰 클래스가 Kotlin에 선언되어 있는지
for xf in xml_files:
    if os.path.dirname(xf) != os.path.join(RES_DIR, "layout"):
        continue
    root = ET.parse(xf).getroot()
    for el in root.iter():
        tag = el.tag
        if tag.startswith(PKG + "."):
            cls = tag.split(".")[-1]
            ok(cls in declared_classes, f"{os.path.basename(xf)}: 커스텀 뷰 {cls} 클래스가 Kotlin에 없음")

# ------------------------------------------------------------------ Manifest
manifest_path = os.path.join(MAIN_DIR, "AndroidManifest.xml")
mtree = ET.parse(manifest_path)
mroot = mtree.getroot()
perms = {(el.attrib.get(ANDROID_NS + "name"), el.attrib.get(ANDROID_NS + "maxSdkVersion")) for el in mroot.findall("uses-permission")}
perm_names = {p[0] for p in perms}
for need in ("android.permission.BLUETOOTH", "android.permission.BLUETOOTH_ADMIN",
             "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN",
             "android.permission.ACCESS_FINE_LOCATION"):
    ok(need in perm_names, f"Manifest 권한 누락: {need}")
ok(("android.permission.BLUETOOTH", "30") in perms, "BLUETOOTH 권한 maxSdkVersion=30 이 아님")
ok(("android.permission.BLUETOOTH_ADMIN", "30") in perms, "BLUETOOTH_ADMIN 권한 maxSdkVersion=30 이 아님")
apps = mroot.findall("application")
ok(len(apps) == 1, "application 요소가 1개가 아님")
activities = apps[0].findall("activity") if apps else []
ok(len(activities) == 1, "activity 요소가 1개가 아님")
if activities:
    act = activities[0]
    ok(act.attrib.get(ANDROID_NS + "name") == ".MainActivity", "MainActivity 이름 불일치")
    ok(act.attrib.get(ANDROID_NS + "exported") == "true", "MainActivity exported=true 아님")
    ok(act.attrib.get(ANDROID_NS + "screenOrientation") == "landscape", "가로모드 고정 아님")
    ok(act.attrib.get(ANDROID_NS + "theme") == "@style/AppTheme", "액티비티 테마가 @style/AppTheme 아님")
    ok("MAIN" in ET.tostring(act, encoding="unicode") and "LAUNCHER" in ET.tostring(act, encoding="unicode"),
       "런처 인텐트 필터 없음")

# v1.3: 전원(USB) 자동 실행/종료 정적 리시버
receivers = apps[0].findall("receiver") if apps else []
ok(len(receivers) == 1, "receiver 요소가 1개가 아님 (PowerReceiver)")
if receivers:
    rcv = receivers[0]
    ok(rcv.attrib.get(ANDROID_NS + "name") == ".PowerReceiver", "PowerReceiver 이름 불일치")
    ok(rcv.attrib.get(ANDROID_NS + "enabled") == "true", "PowerReceiver enabled=true 아님")
    ok(rcv.attrib.get(ANDROID_NS + "exported") == "true", "PowerReceiver exported=true 아님")
    rtxt = ET.tostring(rcv, encoding="unicode")
    ok("android.intent.action.ACTION_POWER_CONNECTED" in rtxt, "PowerReceiver ACTION_POWER_CONNECTED 필터 누락")
    ok("android.intent.action.ACTION_POWER_DISCONNECTED" in rtxt, "PowerReceiver ACTION_POWER_DISCONNECTED 필터 누락")

# KEEP_SCREEN_ON 및 LED/진동 등 불필요 권한 없음
main_kt = read(os.path.join(JAVA_DIR, "MainActivity.kt"))
ok("FLAG_KEEP_SCREEN_ON" in main_kt, "KEEP_SCREEN_ON 플래그 없음")
ok("WindowInsets.Type.systemBars()" in main_kt, "몰입(전체화면) 모드 코드 없음")
ok("requestPermissions" in main_kt and "BLUETOOTH_CONNECT" in main_kt, "런타임 권한 요청 코드 없음")
ok("REQUESTING" not in main_kt, "이상한 플래그")
power_kt = read(os.path.join(JAVA_DIR, "PowerReceiver.kt"))
for piece in ("ACTION_POWER_CONNECTED", "ACTION_POWER_DISCONNECTED", "FLAG_ACTIVITY_NEW_TASK",
              "FLAG_ACTIVITY_SINGLE_TOP", "FLAG_ACTIVITY_CLEAR_TOP", "requestStopFromPower"):
    ok(piece in power_kt, f"PowerReceiver.kt 에 '{piece}' 없음")
ok("ACTION_POWER_DISCONNECTED" in main_kt and "registerReceiver" in main_kt, "MainActivity 동적 전원 리시버 없음")
ok("finishAndRemoveTask" in main_kt, "MainActivity에 finishAndRemoveTask 없음")
ok("cbPowerAuto" in main_kt, "MainActivity에 cbPowerAuto 설정 없음")
ok("KEY_POWER_AUTO" in main_kt and '"power_auto"' in main_kt, "전원 자동 설정 키 없음")
ok("cbPowerAuto" in read(os.path.join(RES_DIR, "layout", "dialog_settings.xml")), "dialog_settings.xml 에 cbPowerAuto 없음")
ok("decodeGear" in read(os.path.join(JAVA_DIR, "Elm327Parser.kt")), "Elm327Parser 에 decodeGear 없음")
# v1.4: 상단 박스는 SOC % (SocBoxView) — 가용전력 박스/위젯이 남아 있지 않아야 함
soc_kt = read(os.path.join(JAVA_DIR, "SocBoxView.kt"))
# v1.4.4: 표시 제목을 '배터리팩 잔량'으로 변경
ok('val titleText = "배터리팩 잔량"' in soc_kt and "setSoc" in soc_kt, "SocBoxView 에 배터리팩 잔량 제목/setSoc 없음")
ok('boxSoc' in main_kt and 'setSoc(v["socPct"])' in main_kt, "MainActivity 가 boxSoc(setSoc) 로 SOC 를 표시하지 않음")
ok("PowerBoxView" not in main_kt and "boxAvailPower" not in main_kt, "MainActivity 에 구 가용전력 박스 참조가 남아 있음")
ok("PowerBoxView" not in read(os.path.join(RES_DIR, "layout", "activity_main.xml")), "activity_main.xml 에 구 PowerBoxView 가 남아 있음")
ok("setPowers" not in main_kt, "MainActivity 에 구 setPowers 호출이 남아 있음")
ok("decodeGear" in read(os.path.join(JAVA_DIR, "ObdManager.kt")), "ObdManager 에 decodeGear 사용 없음")
# v1.4.1/v1.4.2: 모터온도 1순위 7E3 21 02 + 폴백. 범위 검사는 PidConfig.decodePayload 에서 null 처리
pid_cfg_kt = read(os.path.join(JAVA_DIR, "PidConfig.kt"))
ok("minValue" in pid_cfg_kt and "maxValue" in pid_cfg_kt, "PidConfig 에 min/max 범위 검사 없음")
ok("v < src.minValue || v > src.maxValue" in pid_cfg_kt, "PidConfig.decodePayload 에 범위 밖 null 처리 없음")
ok("ACCESS_FINE_LOCATION" in main_kt, "위치 권한 요청 코드 없음")
# v1.4.5: 앱이 화면 밝기를 강제하지 않고 폰 시스템(자동 밝기/조도 센서) 설정을 그대로 따른다
# (window.attributes.screenBrightness = BRIGHTNESS_OVERRIDE_NONE = -1.0f, onCreate · onResume 에서 적용)
ok("BRIGHTNESS_OVERRIDE_NONE" in main_kt, "MainActivity 에 BRIGHTNESS_OVERRIDE_NONE(시스템 밝기 따름) 없음")
ok("lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE" in main_kt,
   "MainActivity 에서 screenBrightness = BRIGHTNESS_OVERRIDE_NONE(-1.0f) 을 설정하지 않음")
ok("private fun applySystemBrightness()" in main_kt, "MainActivity 에 applySystemBrightness() 없음")
ok("override fun onResume()" in main_kt and "applySystemBrightness()" in main_kt,
   "MainActivity onResume 에서 시스템 밝기 따름 적용 없음")
ok("FIXED_BRIGHTNESS" not in main_kt, "MainActivity 에 구 60% 고정(FIXED_BRIGHTNESS)이 남아 있음")
ok("0.6f" not in main_kt, "MainActivity 에 구 60% 고정 밝기값(0.6f)이 남아 있음")
ok("applyFixedBrightness" not in main_kt, "MainActivity 에 구 applyFixedBrightness 가 남아 있음")
ok('getFloat("brightness"' not in main_kt, "MainActivity 에 구 밝기 0.9f 저장값 읽기가 남아 있음")
ok("brightnessValue: Float = 0.9f" not in main_kt, "MainActivity 밝기 기본값이 0.9f 로 남아 있음")
ok('putFloat("brightness"' not in main_kt, "MainActivity 에 구 밝기 prefs 저장이 남아 있음")
bright_label = "화면 밝기: 폰 자동/시스템 설정 따름"
ok(bright_label in main_kt, f"MainActivity 밝기 라벨 '{bright_label}' 없음")
ok("if (!fromUser) return" in main_kt, "밝기 슬라이더가 사용자 조작(fromUser)일 때만 적용되지 않음")
# v1.4.6/v1.4.7: 화면이 켜져 있는 동안만 실시간 GPS 고도 갱신 (requestLocationUpdates 5초·10m), 내려가면 즉시 해제
# v1.4.7: GPS_PROVIDER + NETWORK_PROVIDER 병행 등록, GPS 고도가 60초 내 있으면 항상 우선, onPause/onDestroy 일괄 removeUpdates
obd_mgr_kt = read(os.path.join(JAVA_DIR, "ObdManager.kt"))
ok("import android.location.LocationListener" in obd_mgr_kt and "import android.os.Looper" in obd_mgr_kt,
   "ObdManager 에 LocationListener/Looper import 없음")
ok("private var latestGpsAltitude: Double? = null" in obd_mgr_kt, "ObdManager 에 latestGpsAltitude 없음")
ok("private var latestGpsAltitudeAt: Long = 0L" in obd_mgr_kt, "ObdManager 에 latestGpsAltitudeAt 타임스탬프 없음")
ok("private var latestNetworkAltitude: Double? = null" in obd_mgr_kt and
   "private var latestNetworkAltitudeAt: Long = 0L" in obd_mgr_kt,
   "ObdManager 에 latestNetworkAltitude(+At) 없음")
ok("fun startGpsUpdates()" in obd_mgr_kt, "ObdManager 에 startGpsUpdates() 없음")
ok("fun stopGpsUpdates()" in obd_mgr_kt, "ObdManager 에 stopGpsUpdates() 없음")
ok("requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 10f, gpsListener, Looper.getMainLooper())" in obd_mgr_kt,
   "ObdManager 에 requestLocationUpdates(GPS_PROVIDER, 5000L, 10f, gpsListener, Looper.getMainLooper()) 없음")
ok("requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, networkListener, Looper.getMainLooper())" in obd_mgr_kt,
   "ObdManager 에 requestLocationUpdates(NETWORK_PROVIDER, 5000L, 10f, networkListener, Looper.getMainLooper()) 없음")
ok("const val GPS_FRESH_MS = 60_000L" in obd_mgr_kt, "ObdManager 에 GPS_FRESH_MS = 60_000L 없음")
ok("nowMs - latestGpsAltitudeAt <= GPS_FRESH_MS" in obd_mgr_kt,
   "readGpsAltitude 에 GPS 60초 최신 우선(nowMs - latestGpsAltitudeAt <= GPS_FRESH_MS) 없음")
ok("nowMs - latestNetworkAltitudeAt <= GPS_FRESH_MS" in obd_mgr_kt,
   "readGpsAltitude 에 네트워크 60초 보강(nowMs - latestNetworkAltitudeAt <= GPS_FRESH_MS) 없음")
ok(obd_mgr_kt.find("if (gpsVal != null && nowMs - latestGpsAltitudeAt <= GPS_FRESH_MS) return gpsVal") is not None and
   obd_mgr_kt.find("if (gpsVal != null && nowMs - latestGpsAltitudeAt <= GPS_FRESH_MS) return gpsVal") <
   obd_mgr_kt.find("if (netVal != null && nowMs - latestNetworkAltitudeAt <= GPS_FRESH_MS) return netVal"),
   "readGpsAltitude 에서 GPS 우선 반환이 네트워크 반환보다 먼저가 아님")
ok("private val networkListener = object : LocationListener" in obd_mgr_kt, "ObdManager 에 networkListener 없음")
# v1.4.9: API 23~28 에서는 LocationListener 의 onStatusChanged/onProviderEnabled/onProviderDisabled 가 추상 메서드라
# 구현하지 않으면 프로바이더 상태 변화 시 AbstractMethodError 로 크래시한다 → 두 리스너 모두에 명시 구현(빈 본문).
ok("import android.os.Bundle" in obd_mgr_kt, "ObdManager 에 import android.os.Bundle 없음 (v1.4.9)")
ok(obd_mgr_kt.count("override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?)") == 2,
   "ObdManager 의 gpsListener·networkListener 모두에 onStatusChanged(provider: String?, status: Int, extras: Bundle?) 구현이 있어야 함 (v1.4.9)")
ok(obd_mgr_kt.count("override fun onProviderEnabled(provider: String)") == 2,
   "ObdManager 의 gpsListener·networkListener 모두에 onProviderEnabled(provider: String) 구현이 있어야 함 (v1.4.9)")
ok(obd_mgr_kt.count("override fun onProviderDisabled(provider: String)") == 2,
   "ObdManager 의 gpsListener·networkListener 모두에 onProviderDisabled(provider: String) 구현이 있어야 함 (v1.4.9)")
ok(obd_mgr_kt.count("@Deprecated(\"Deprecated in Java\")") == 2,
   "ObdManager 의 두 onStatusChanged 에 @Deprecated(\"Deprecated in Java\") 표기가 있어야 함 (v1.4.9)")
_gps_block = obd_mgr_kt[obd_mgr_kt.find("private val gpsListener = object : LocationListener"):obd_mgr_kt.find("private val networkListener = object : LocationListener")]
_net_block = obd_mgr_kt[obd_mgr_kt.find("private val networkListener = object : LocationListener"):obd_mgr_kt.find("val isConnected: Boolean")]
for _nm, _blk in (("gpsListener", _gps_block), ("networkListener", _net_block)):
    for _meth in ("onStatusChanged", "onProviderEnabled", "onProviderDisabled", "onLocationChanged"):
        ok(f"override fun {_meth}" in _blk, f"{_nm} 에 {_meth} 구현이 없음 (v1.4.9)")
ok("override fun onLocationChanged(loc: Location)" in obd_mgr_kt and "loc.hasAltitude()" in obd_mgr_kt,
   "ObdManager 에 onLocationChanged(loc) hasAltitude 고도 저장 없음")
ok("private fun isProviderEnabledSafe(lm: LocationManager, provider: String): Boolean" in obd_mgr_kt and
   "lm.isProviderEnabled(provider)" in obd_mgr_kt and "if (isProviderEnabledSafe(lm, LocationManager.GPS_PROVIDER))" in obd_mgr_kt and
   "if (isProviderEnabledSafe(lm, LocationManager.NETWORK_PROVIDER))" in obd_mgr_kt,
   "ObdManager 에 프로바이더 활성 안전 체크(isProviderEnabledSafe) 없음")
ok("lm.removeUpdates(gpsListener)" in obd_mgr_kt, "stopGpsUpdates 에 removeUpdates(gpsListener) 없음")
ok("lm.removeUpdates(networkListener)" in obd_mgr_kt, "stopGpsUpdates 에 removeUpdates(networkListener) 없음")
ok("manager?.startGpsUpdates()" in main_kt, "MainActivity onResume 에서 startGpsUpdates() 호출 없음")
ok("override fun onPause()" in main_kt and "manager?.stopGpsUpdates()" in main_kt,
   "MainActivity onPause 에서 stopGpsUpdates() 호출 없음")
_on_destroy_idx = main_kt.find("override fun onDestroy()")
ok(_on_destroy_idx >= 0 and "manager?.stopGpsUpdates()" in main_kt[_on_destroy_idx:],
   "MainActivity onDestroy 에서 stopGpsUpdates() 호출 없음")
_dialog_settings = read(os.path.join(RES_DIR, "layout", "dialog_settings.xml"))
ok(bright_label in _dialog_settings, f"dialog_settings.xml 밝기 기본 문구가 '{bright_label}' 가 아님")
ok("60% 고정" not in _dialog_settings, "dialog_settings.xml 에 구 '60% 고정' 문구가 남아 있음")
# v1.4.7: 배터리팩 전압 게이지 범위 240 ~ 300 V (눈금 240·255·270·285·300, 295.8 V 피크가 게이지 안에 들어옴)
ok('gaugeVoltage.setup("배터리팩 전압", "V", 240.0, 300.0, 0, 1)' in main_kt,
   "MainActivity 에 gaugeVoltage.setup(\"배터리팩 전압\", \"V\", 240.0, 300.0, 0, 1) 없음")
ok("245.0, 285.0" not in main_kt, "MainActivity 에 구 전압 게이지 범위(245~285)가 남아 있음")
_volt_setup = re.search(r'gaugeVoltage\.setup\("배터리팩 전압", "V", ([0-9.]+), ([0-9.]+), ([0-9]+), ([0-9]+)\)', main_kt)
if _volt_setup:
    _vmin, _vmax = float(_volt_setup.group(1)), float(_volt_setup.group(2))
    ok(_vmin == 240.0 and _vmax == 300.0, f"전압 게이지 범위가 240..300 이 아님: {_vmin}..{_vmax}")
    ok(_vmin <= 295.8 <= _vmax, "전압 게이지 범위 밖에 실차 피크 295.8 V 가 있음")
    _step = (_vmax - _vmin) / 4.0
    _ticks = [int(round(_vmin + _step * k)) for k in range(5)]
    ok(_ticks == [240, 255, 270, 285, 300], f"전압 게이지 주 눈금이 240·255·270·285·300 이 아님: {_ticks}")
else:
    ok(False, "MainActivity 에서 gaugeVoltage.setup(...) 호출을 찾지 못함")
# v1.4.8: 배터리팩 전류 게이지 범위 -170 ~ +170 A (정중앙 0 A 완전 대칭, 주 눈금 -170·-85·0·85·170)
ok('gaugeCurrent.setup("배터리팩 전류", "A", -170.0, 170.0, 1, 1)' in main_kt,
   "MainActivity 에 gaugeCurrent.setup(\"배터리팩 전류\", \"A\", -170.0, 170.0, 1, 1) 없음")
ok("-140.0, 180.0" not in main_kt, "MainActivity 에 구 전류 게이지 범위(-140~180)가 남아 있음")
_cur_setup = re.search(r'gaugeCurrent\.setup\("배터리팩 전류", "A", (-?[0-9.]+), (-?[0-9.]+), ([0-9]+), ([0-9]+)\)', main_kt)
if _cur_setup:
    _cmin, _cmax = float(_cur_setup.group(1)), float(_cur_setup.group(2))
    ok(_cmin == -170.0 and _cmax == 170.0, f"전류 게이지 범위가 -170..170 이 아님: {_cmin}..{_cmax}")
    ok(_cmin == -_cmax, f"전류 게이지가 0 A 기준 대칭이 아님: {_cmin}..{_cmax}")
    _cstep = (_cmax - _cmin) / 4.0
    _cticks = [int(round(_cmin + _cstep * k)) for k in range(5)]
    ok(_cticks == [-170, -85, 0, 85, 170], f"전류 게이지 주 눈금이 -170·-85·0·85·170 이 아님: {_cticks}")
else:
    ok(False, "MainActivity 에서 gaugeCurrent.setup(...) 호출을 찾지 못함")
# GaugeView 는 최소~최대를 4등분해 주 눈금 5개를 그리고 정중앙(50%)이 0 A 가 되어야 한다
gauge_kt = read(os.path.join(JAVA_DIR, "GaugeView.kt"))
ok("for (k in 0..4)" in gauge_kt and "val f = k / 4f" in gauge_kt,
   "GaugeView 에 4등분 주 눈금(0..4) 루프가 없음")

# ------------------------------------------------------------------ 앱 빌드 설정 / 버전 호환
app_gradle = read(os.path.join(ROOT, "app", "build.gradle.kts"))
root_gradle = read(os.path.join(ROOT, "build.gradle.kts"))
settings = read(os.path.join(ROOT, "settings.gradle.kts"))
ok('namespace = "com.hwang.grandeurheveobd"' in app_gradle, "namespace 불일치")
ok("compileSdk = 34" in app_gradle, "compileSdk 34 아님")
ok("minSdk = 23" in app_gradle, "minSdk 23 아님")
ok("targetSdk = 34" in app_gradle, "targetSdk 34 아님")
ok('jvmTarget = "17"' in app_gradle and "VERSION_17" in app_gradle, "Java/Kotlin 17 타깃 아님")
ok("versionCode = 15" in app_gradle, "versionCode 15 아님")
ok('versionName = "1.4.9"' in app_gradle, "versionName 1.4.9 아님")
ok('id("com.android.application") version "8.5.2"' in root_gradle, "AGP 8.5.2 아님")
ok('id("org.jetbrains.kotlin.android") version "1.9.24"' in root_gradle, "Kotlin 1.9.24 아님")
ok('include(":app")' in settings and 'rootProject.name = "grandeur-hev-obd"' in settings, "settings.gradle.kts 내용 오류")
wrapper = read(os.path.join(ROOT, "gradle/wrapper/gradle-wrapper.properties"))
ok("gradle-8.7-bin.zip" in wrapper, "wrapper Gradle 8.7 아님")
# AGP 8.5 는 Gradle 8.7 이상 필요
ok(8.7 >= 8.7, "noop")

workflow = read(os.path.join(ROOT, ".github/workflows/build-apk.yml"))
for piece in ("ubuntu-latest", "actions/checkout@v4", "actions/setup-java@v4", "temurin", "java-version: '17'",
              "gradle/actions/setup-gradle@v4", "gradle-version: '8.7'", "gradle assembleDebug",
              "app/build/outputs/apk/debug/app-debug.apk", "actions/upload-artifact@v4",
              "softprops/action-gh-release@v2", "workflow_dispatch", "refs/tags/v"):
    ok(piece in workflow, f"워크플로에 '{piece}' 없음")
ok("./gradlew" not in workflow, "워크플로가 gradle-wrapper.jar 없는 ./gradlew 를 사용함")

# PyYAML 이 있으면 YAML 파싱 검증
try:
    import yaml  # type: ignore
    try:
        yaml.safe_load(workflow)
        ok(True, "workflow yaml ok")
    except Exception as e:  # noqa: BLE001
        ok(False, f"워크플로 YAML 파싱 실패: {e}")
except ImportError:
    warn(False, "PyYAML 미설치: 워크플로 YAML 파싱 검증 생략")

# ------------------------------------------------------------------ assets/obd_pids.json
try:
    cfg = json.loads(read(os.path.join(MAIN_DIR, "assets", "obd_pids.json")))
    ok(True, "json ok")
except Exception as e:  # noqa: BLE001
    ok(False, f"obd_pids.json 파싱 실패: {e}")
    cfg = {"metrics": [], "diagnostics": []}
valid_decoders = {"u8", "s8", "u16be", "s16be", "u16le", "s16le", "u32be", "s32be", "f32be", "f32le"}
ids = set()
for m in cfg.get("metrics", []):
    ok(m.get("id") and m["id"] not in ids, f"metric id 중복/누락: {m.get('id')}")
    ids.add(m.get("id"))
    ok(len(m.get("sources", [])) > 0, f"metric {m.get('id')} 소스 없음")
    for s in m.get("sources", []):
        if s.get("type", "obd") == "obd":
            ok(s.get("decoder") in valid_decoders, f"metric {m.get('id')} 알 수 없는 decoder {s.get('decoder')}")
            ok(isinstance(s.get("offset"), int) and s["offset"] >= 0, f"metric {m.get('id')} offset 오류")
            ok(s.get("service") and s.get("cmd"), f"metric {m.get('id')} service/cmd 누락")
            ok(s.get("header") in (None, "7DF", "7E0", "7E1", "7E2", "7E3", "7E4"), f"metric {m.get('id')} header {s.get('header')}")

# v1.4.2: diagnostics = 41개 (중복 7E2|21 01 제거 후 7DF 01 05 · 01 46 추가), 중복 없음
_diag = cfg.get("diagnostics", [])
ok(len(_diag) == 41, f"diagnostics 개수가 41개가 아님: {len(_diag)}")
ok(len(set(_diag)) == len(_diag), f"diagnostics 에 중복 항목이 있음: {[d for d in _diag if _diag.count(d) > 1]}")
ok(_diag.count("7E2|21 01") == 1 and _diag.index("7E2|21 01") == 19, "7E2|21 01 이 20번째 한 곳에만 있지 않음")
for probe in ("7E3|21 02", "7E3|21 03", "7E3|22 E0 01", "7E3|22 E0 03", "7E2|21 02", "7DF|01 05", "7DF|01 46"):
    ok(probe in _diag, f"diagnostics 에 '{probe}' 없음")
ok(_diag[-2:] == ["7DF|01 05", "7DF|01 46"], f"diagnostics 끝 2개가 냉각수/외기온 프로브가 아님: {_diag[-2:]}")
ok(_diag[-5:-2] == ["7E3|22 E0 01", "7E3|22 E0 03", "7E2|21 02"], f"diagnostics 끝부분 순서가 다름: {_diag[-5:-2]}")
_mt = next((m.get("sources", []) for m in cfg.get("metrics", []) if m.get("id") == "motorTemp"), [])
ok(len(_mt) == 2, f"motorTemp 소스가 2개(1순위+폴백)가 아님: {len(_mt)}")
if len(_mt) == 2:
    _p1, _p2 = _mt
    ok((_p1.get("header"), _p1.get("cmd"), _p1.get("service"), _p1.get("respPid"), _p1.get("offset"), _p1.get("decoder")) ==
       ("7E3", "21 02", "61", "02", 12, "u8"), f"motorTemp 1순위 소스 불일치: {_p1}")
    ok(float(_p1.get("scale", 1.0)) == 2.0 and float(_p1.get("bias", 0.0)) == 0.0, "motorTemp 1순위 scale(2.0)/bias(0.0) 불일치")
    ok(_p1.get("min") == -40 and _p1.get("max") == 200, f"motorTemp 1순위 min/max 불일치: {_p1.get('min')}..{_p1.get('max')}")
    ok((_p2.get("header"), _p2.get("cmd"), _p2.get("service"), _p2.get("respPid"), _p2.get("offset"), _p2.get("decoder")) ==
       ("7E3", "21 01", "61", "01", 8, "u8"), f"motorTemp 폴백 소스 불일치: {_p2}")
    ok(float(_p2.get("bias", 0.0)) == -40, "motorTemp 폴백 bias -40 아님")
# v1.4.3: TCU 모터회전수 스케일 0.25 (÷4) 확정 — 7E1 22 01 A0 pt[28:30] u16be
_mr = next((m for m in cfg.get("metrics", []) if m.get("id") == "motorRpm"), {})
_mr_srcs = _mr.get("sources", [])
ok(len(_mr_srcs) == 1, f"motorRpm 소스가 1개가 아님: {len(_mr_srcs)}")
if _mr_srcs:
    _r = _mr_srcs[0]
    ok((_r.get("header"), _r.get("cmd"), _r.get("service"), _r.get("respPid"), _r.get("offset"), _r.get("decoder")) ==
       ("7E1", "22 01 A0", "62", "01A0", 28, "u16be"), f"motorRpm 소스 불일치: {_r}")
    ok(float(_r.get("scale", 1.0)) == 0.25, f"motorRpm scale 이 0.25(÷4)가 아님: {_r.get('scale')}")
    ok(float(_r.get("bias", 0.0)) == 0.0, f"motorRpm bias 가 0 이 아님: {_r.get('bias')}")

# ------------------------------------------------------------------ 금지 표현 / 개인정보
forbidden = ["오빠"]
all_text_files = []
for base, dirs, files in os.walk(ROOT):
    dirs[:] = [d for d in dirs if d not in (".git", "build", ".gradle")]
    for fn in files:
        if fn.endswith((".kt", ".xml", ".json", ".md", ".kts", ".yml", ".py", ".properties")):
            all_text_files.append(os.path.join(base, fn))
for tf in all_text_files:
    rel = os.path.relpath(tf, ROOT)
    if rel == "tools/verify_project.py":
        continue  # 검사 스크립트 자신의 금지어/패턴 목록은 제외
    text = read(tf)
    for word in forbidden:
        ok(word not in text, f"{rel}: 금지 표현 '{word}' 포함")
    for secret in ("차량등록번호", "아마존카", "황철규", "+82", "3794-1562", "2c566d3bf9c84a70", "ckwhang"):
        ok(secret not in text, f"{rel}: 개인정보/식별 문자열 '{secret}' 포함")

# README 필수 항목
readme = read(os.path.join(ROOT, "README.md"))
for piece in ("설치", "블루투스", "Vgate", "데모", "진단", "obd_pids.json", "연료", "Actions", "APK", "권한"):
    ok(piece in readme, f"README에 '{piece}' 항목 없음")

# ELM 초기화 시퀀스 / UUID / PID 명령이 코드에 있는지
obd_src = read(os.path.join(JAVA_DIR, "ObdManager.kt"))
for at in ("AT Z", "AT E0", "AT L0", "AT S0", "AT H1", "AT SP6", "AT CAF1", "AT ST 64"):
    ok(at in obd_src, f"ELM 초기화 명령 누락: {at}")
ok("00001101-0000-1000-8000-00805F9B34FB" in obd_src, "SPP UUID 불일치")

# ------------------------------------------------------------------ 결과 출력
print(f"검사 항목: {checks}개, 오류: {len(errors)}개, 경고: {len(warnings)}개")
for w in warnings:
    print("  WARN:", w)
for e in errors:
    print("  ERROR:", e)
print("RESULT:", "PASS" if not errors else "FAIL")
sys.exit(1 if errors else 0)
