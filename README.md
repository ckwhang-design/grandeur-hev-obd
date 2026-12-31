# 그랜저 HEV OBD 대시보드 (grandeur-hev-obd)

더 뉴 그랜저 하이브리드 IG (2020년형 · G4KK 2.4L HEV)를 **Vgate iCar Pro 2S (ELM327 V2.3, Bluetooth Classic SPP)** 로 읽어
구형 **갤럭시 노트4 (Android 6.0 Marshmallow, minSdk 23)** 부터 최신 안드로이드 폰까지 세로 화면을 **가로 고정 대시보드**로 보여 주는 전용 앱입니다.

- 언어: Kotlin (Android SDK만 사용, 외부 라이브러리/AndroidX 없음 → 빌드가 단순하고 오래된 기기에서 가볍습니다)
- minSdk 23 / targetSdk 34 / compileSdk 34 / Java 17 / AGP 8.5.2 / Kotlin 1.9.24 / Gradle 8.7
- 빌드: GitHub Actions (`.github/workflows/build-apk.yml`) — 래퍼 jar 없이 `gradle assembleDebug` 실행, 산출물 `app-debug.apk` 아티팩트 업로드

---

## 1. 화면 구성 (스프레드시트 스타일 직선 격자, 참고 도면과 동일 배치)

가로 고정, 전체화면 몰입 모드, 화면 항상 켜짐(`KEEP_SCREEN_ON`), 검정 배경 + 고대비(녹색/노란색/흰색), 노안 배려 큰 글씨.
모든 칸은 **둥근 모서리·간격 없이 1dp 얇은 단선**(`#4A5568`)으로 딱 붙어 나뉜 직선 격자이며, 셀 배경은 매트 검정(`#050607`)으로 통일했습니다.

| 위치 | 항목 | 표시 |
|---|---|---|
| 상단 좌측 (1/3 폭) | `배터리 전압 xx.x V` | 셀 상단 중앙 제목에 현재값(숫자 노란색) 실시간 표시. 셀 전체가 12.3 ~ 14.7 V 라인 그래프(녹색 선, Y 0.3 V 간격 눈금, 최근 10초) |
| 상단 중앙 (1/3 폭) | `배터리팩 전류` | 반원 게이지 −140 ~ +180 A, 흰 바늘, 현재 큰 노란 숫자, `최고:` / `최저:` 피크 |
| 상단 우측 (1/3 폭) | `배터리팩 전압` | 반원 게이지 245 ~ 285 V, 흰 바늘, 현재 큰 노란 숫자, `최고:` / `최저:` 피크 |
| 하단 좌측 (1/3 폭, 3×2 격자) | `냉각수온도` `모터온도` `미션오일온도` · `연료잔량` `GPS 고도` `기어단수` | 셀 좌상단 흰 제목 + 가운데 큰 노란 숫자 + 하단 단위(`°C`/`L`/`m`) |
| 하단 우측 (2/3 폭, 3칸) | `모터회전수` / `엔진회전수` / `엔진부하` | 상단 제목 + 초대형 노란 숫자 + 하단 단위(`RPM` / `RPM` / `%`) |
| 하단 우측 끝 | ⚙(톱니) | `엔진부하` 칸 우하단 모서리에 작고 은은하게(반투명) — 탭하면 설정·진단 다이얼로그 (연결됨이면 녹색, 아니면 회청색) |

격자 정렬: 하단 좌측 3×2 영역은 상단 좌측 칸과 같은 1/3 폭이라, 상단 좌/중 경계선과 하단 좌측/우측 경계선이 **일직선으로 딱 맞습니다**.
값이 없거나 응답이 없는 항목은 `--` 로 표시되며 앱은 절대 종료되지 않습니다.

---

## 2. 설치 및 빌드

### 2.1 GitHub Actions 로 APK 받기
1. 이 저장소 **Actions** 탭 → `Build Debug APK` 워크플로가 `main` 푸시마다 자동 실행됩니다.
2. 실행 결과의 **Artifacts** 에서 `grandeur-hev-obd-apk` (안에 `app-debug.apk`) 를 내려받습니다.
3. `v*` 태그를 푸시하거나 **Run workflow** 시 `release_tag` (예: `v1.0`)를 입력하면 **Releases** 에도 APK가 첨부됩니다.

### 2.2 노트4에 설치
1. 받은 `app-debug.apk` 를 노트4로 옮깁니다 (USB, 클라우드, 메신저 등).
2. 폰 설정 → **보안 → 출처를 알 수 없는 앱 설치** 를 허용한 뒤 APK를 눌러 설치합니다.
3. 첫 실행 시 **위치(GPS) 권한** 을 허용하세요. (Android 6.0: 블루투스 권한은 설치 시 자동 부여, 위치는 GPS 고도와 페어링 기기 조회에 필요)
   Android 12 이상 폰에서는 **근처 기기(블루투스) 권한** 도 함께 허용합니다.

### 2.3 어댑터 준비 (최초 1회)
1. Vgate iCar Pro 2S 를 차량 OBD-II 단자(운전석 아래)에 꽂고 시동(또는 전원 ON) 상태로 둡니다.
2. 노트4 설정 → **블루투스** 에서 어댑터(`Vgate` / `iCar` / `OBD…`)를 **페어링(PIN 1234 또는 0000)** 합니다.
3. 앱 실행 → 오른쪽 아래 ⚙ → 목록에서 어댑터 선택 → **[연결]**.
   이후에는 저장된 기기로 앱 시작 시 자동 재연결을 계속 시도합니다.

---

## 3. 설정(⚙) 다이얼로그

1. **블루투스 기기 선택** — 페어링된 기기를 `Vgate` / `iCar` / `OBD` 우선으로 정렬해 표시. [새로고침] [연결] [해제].
2. **피크(최고/최저) 리셋** — 두 게이지의 최고/최저 기록을 지웁니다.
3. **데모 모드** — 차 밖에서 게이지·그래프·숫자가 실제처럼 움직이는지 즉시 확인. (실차 연결 안 함)
4. **연료 탱크 용량 (L)** — 기본 **65 L**, 20~150 L 사이에서 변경·저장. 연료잔량(%)을 L로 환산해 표시합니다.
5. **글씨 배율 / 화면 밝기** — 글씨 배율 50~150%(기본 100%), 밝기 10~100%(기본 90%). 값은 즉시 반영·저장됩니다.
6. **커스텀 PID (obd_pids.json) 편집/적용** — 내장 `assets/obd_pids.json` 대신 전체 JSON을 붙여넣어 적용하거나, 앱 전용 외부 폴더의 `obd_pids.json` 파일을 불러옵니다.
7. **RAW 진단 스캔** — 아래 5장 참고.

---

## 4. PID 매핑 (기본 내장 `obd_pids.json`)

ELM327 초기화: `AT Z` → `AT E0` → `AT L0` → `AT S0` → `AT H1` → `AT SP6` → `AT CAF1` → `AT ST 64`
응답은 ISO-TP(ISO 15765-2) 멀티프레임을 재조립하고, 요청 헤더별 응답 ECU(7DF→7E8~7EF, 7E4→7EC 등)를 필터링합니다.

각 항목은 **소스 후보들을 순서대로 시도**해 처음으로 실제 응답한 소스를 자동 기억(캐시)합니다. 모든 후보가 실패한 항목은 10초에 한 번만 다시 시도합니다.

| 항목 | 1순위 | 2순위 | 3순위 | 해석 |
|---|---|---|---|---|
| 배터리전압 | `AT RV` | `7DF 01 42` | — | AT RV 문자열의 `xx.xV`, 실패 시 제어모듈 전압 `/1000` |
| 배터리 팩 전류 | `7E4 01 9A` | `7E4 21 01` | `7E4 22 01 01` | 01 9A: data[2..3] signed ÷10 · 2101: data[8..9] signed ÷10 · 220101: data[7..8] signed ÷10 |
| 배터리 팩 전압 | `7E4 01 9A` | `7E4 21 01` | `7E4 22 01 01` | 01 9A: data[0..1] ÷64 · 2101: data[10..11] ÷10 · 220101: data[9..10] ÷10 |
| 냉각수온도 | `7DF 01 05` | — | — | A − 40 |
| 모터온도 | `7E3 22 E0 02` | `7E3 22 01 02` | — | data[9..10] signed ÷100 |
| 미션오일온도 | `7E1 21 A0` | `7E1 22 01 A0` | — | data[11] (2101) / data[10] (2201A0) − 40 |
| 연료잔량 | `7DF 01 2F` | — | — | A×100/255 % → 탱크 용량(L)으로 환산 |
| GPS Height | Android GPS 고도 | — | — | `LocationManager.GPS_PROVIDER` |
| 기어(셀렉터) | `7E1 22 01 A0` | — | — | data[17] → 0=P, 5/8=D, 6/9=N, 7/10=R, 11=P, 12=M |
| 기어단수 | `7E1 22 01 A0` | `7E1 21 A0` | `7E1 22 01 A4` / `7E1 21 A1` | data[18] / data[19] / data[20]&0x0F / data[2] (1~8) |
| 모터회전수 | `7E4 22 01 01` | `7E4 21 01` | `7E3 22 E0 02` | data[50..51] / data[51..52] / data[1..2] signed |
| 엔진회전수 | `7DF 01 0C` | `7E1 21 A0` | — | (A×256+B)/4 · 21A0 data[2..3] ÷4 |
| 엔진부하 | `7DF 01 04` | — | — | A×100/255 % |

> **주의**: 7E4 BMS·7E3 모터·7E1 TCU 확장 PID는 연식/차종/펌웨어에 따라 DID와 바이트 위치가 조금씩 다릅니다.
> 위 기본값은 같은 파워트레인 계열(현대 HEV) 자료를 바탕으로 한 **후보값**이며, 실제 차량에서 `--` 로 나오거나 숫자가 이상하면
> **RAW 진단 스캔** 결과를 보고 `obd_pids.json` 의 해당 소스(offset/scale/decoder)만 고치면 됩니다.

---

## 5. RAW 진단 스캔 (실차 보정용)

⚙ → **[RAW 진단 스캔]** 을 누르면 아래 명령을 순서대로 실행하고 **원시 응답을 그대로** 한 화면에 보여 줍니다.

- `AT I`, `AT RV`, `AT DP`
- `7DF 01 00` / `01 20` / `01 40` / `01 80` (표준 PID 지원 비트맵)
- `7E0` ~ `7E4` 각각: `21 01`, `22 01 01`, `01 9A`, `22 01 A4`
- 추가 후보: `7E0 22 E0 01`, `7E1 21 A0`, `7E1 22 01 A0`, `7E1 21 A1`, `7E3 22 E0 02`, `7E3 22 01 02`, `7E4 22 E0 02`

응답이 없는 명령은 `(응답 없음 / 타임아웃)` 으로 표시됩니다. 스캔이 끝나면 화면에서 캡처하거나 **[클립보드 복사]** / **[파일 저장]** (`Android/data/com.hwang.grandeurheveobd/files/obd_scan_YYYYMMDD_HHmmss.txt`) 으로 PC로 옮겨 확인하세요.

### RAW 응답 읽기
- `7EC 10 3E 62 01 01 …` 은 첫 프레임(길이 0x03E=62바이트), 이어지는 `7EC 21 …`, `22 …` 는 연속 프레임입니다. 앱이 자동으로 이어 붙입니다.
- `61 01 …` 응답은 `21 01` 요청, `62 01 01 …` 응답은 `22 01 01` 요청의 양성 응답입니다.
- `7F 22 11` 은 "그 서비스는 지원 안 함", `NO DATA` 는 해당 ECU 응답 없음입니다.

---

## 6. `obd_pids.json` 형식 (오버라이드)

```json
{
  "version": 1,
  "fuelTankLiters": 65,
  "diagnostics": ["AT I", "AT RV", "7E4|21 01"],
  "metrics": [
    {
      "id": "packCurrent", "label": "배터리 팩 전류", "unit": "A", "decimals": 1,
      "sources": [
        { "type": "obd", "header": "7E4", "cmd": "21 01",
          "service": "61", "respPid": "01",
          "offset": 8, "decoder": "s16be", "scale": 0.1, "bias": 0.0, "shift": 0, "mask": -1 }
      ]
    }
  ]
}
```

- `header`: 요청 헤더 (`7DF` 기능 브로드캐스트, `7E0`~`7E4` 물리 요청). 응답은 `7E0→7E8 … 7E4→7EC` 로 자동 매칭.
- `cmd`: ELM327에 보낼 명령 문자열.
- `service` / `respPid`: 응답 paylaod 첫 바이트(예 `62`)와 뒤따르는 에코 바이트(예 `0101`).
- `offset`: service + respPid **뒤 데이터 영역**에서 읽기 시작할 바이트 위치 (0부터).
- `decoder`: `u8` `s8` `u16be` `s16be` `u16le` `s16le` `u32be` `s32be` `f32be` `f32le`.
- `scale` / `bias` / `shift` / `mask`: 값 = `(((raw >> shift) & mask) × scale) + bias` (`mask: -1` 이면 마스크 없음).
- `map`: 정수값 → 문자열 매핑(기어 셀렉터 전용).
- `type`: `obd`(기본) / `atrv` / `gps`.
- diagnostics 항목은 `"헤더|명령"` 또는 `"AT 명령"` 한 줄씩.

오버라이드 우선순위: 설정에서 저장한 JSON → 앱 외부 폴더 `Android/data/com.hwang.grandeurheveobd/files/obd_pids.json` → 내장 `assets/obd_pids.json`.

---

## 7. 프로젝트 구조

```
grandeur-hev-obd/
├─ .github/workflows/build-apk.yml   # GitHub Actions APK 빌드
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradle/wrapper/gradle-wrapper.properties  (jar 없음: 워크플로가 Gradle 8.7 설치)
├─ app/build.gradle.kts
├─ app/src/main/
│  ├─ AndroidManifest.xml
│  ├─ assets/obd_pids.json            # 기본 PID 정의·진단 명령 목록
│  ├─ res/layout/                     # activity_main, dialog_settings, dialog_pid, dialog_diagnostics
│  ├─ res/drawable/                   # ic_settings, ic_launcher (벡터)
│  ├─ res/values/                     # strings, colors, themes
│  └─ java/com/hwang/grandeurheveobd/
│     ├─ MainActivity.kt              # 화면·설정·진단 다이얼로그·권한
│     ├─ ObdManager.kt                # SPP 연결·ELM 초기화·폴링·진단 스캔
│     ├─ Elm327Parser.kt              # ISO-TP 멀티프레임 재조립·헤더 매칭 (순수 Kotlin)
│     ├─ PidConfig.kt                 # JSON 파싱·PID 디코딩 (순수 Kotlin + org.json)
│     ├─ DemoSource.kt                # 데모 모드 데이터
│     ├─ GaugeView.kt                 # 원호 게이지 (바늘·피크)
│     ├─ LineGraphView.kt             # 12V 전압 라인 그래프 + 제목(배터리 전압 xx.x V)
│     ├─ TileView.kt                  # 3×2 직선 격자 작은 셀
│     └─ BigCardView.kt               # 하단 우측 직선 격자 큰 셀 3개
└─ tools/
   ├─ verify_project.py               # 정적 정합성 검증 (SDK 없이 실행)
   └─ test_elm327.py                  # 파서·디코더 파이썬 포팅 단위 테스트
```

---

## 8. 검증 (로컬, Android SDK 없이)

```bash
python3 tools/verify_project.py   # XML/리소스 ID/Kotlin R.id/Manifest/Gradle/워크플로/JSON 점검
python3 tools/test_elm327.py      # ISO-TP 재조립·표준/HEV PID 디코딩 단위 테스트
```

---

## 9. 문제 해결

| 증상 | 확인 |
|---|---|
| 연결 실패: 블루투스가 꺼져 있음 | 폰 블루투스를 켜고 다시 [연결] |
| `ELM327 무응답` | 어댑터가 단자에 끝까지 꽂혔는지, 시동 또는 전원 ON 상태인지 확인 후 재연결 |
| `NO DATA` / `--` | 해당 연식에 다른 DID일 수 있음 → RAW 진단 스캔 후 `obd_pids.json` 오버라이드 |
| 미션오일온도·기어만 안 나옴 | 7E1(TCU)은 21 A0 / 22 01 A0 중 한쪽만 지원하는 경우가 많음 → 스캔 결과로 맞춤 |
| 연료잔량(L)이 실제와 다름 | ⚙ → 연료 탱크 용량을 실제 값으로 조정 |
| GPS 고도가 `--` | 실내에서는 GPS 고도가 안 잡힘(야외에서 수십 초 대기), 위치 권한 허용 확인 |
| 화면이 어둡거나 글씨가 작음 | ⚙ → 밝기/글씨 배율 조절 (기본 밝기 90%, 배율 100%) |

---

## 10. 참고

- 이 앱은 **표시 전용**입니다. 차량 제어·액추에이터 명령은 보내지 않으며, OBD-II 데이터 읽기(`01`,`21`,`22` 서비스)와 `AT` 설정 명령만 사용합니다.
- 주행 중 조작은 피하고, 설정 변경은 정차 중에 하세요.
- Bluetooth Classic SPP만 사용합니다(BLE 전용 어댑터는 연결되지 않음).
