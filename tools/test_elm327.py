#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Elm327Parser.kt / PidConfig.kt 의 로직을 파이썬으로 포팅한 단위 테스트.
- ISO-TP 멀티프레임 재조립 (7E4 21 01 = 61바이트 응답, 7E3 21 01 = 20바이트, 7E1 22 01 A0 = 47바이트)
- 2026-12-31 실차(그랜저 IG HEV 2020 G4KK) RAW 진단 스캔 프레임 그대로 디코딩 (v1.1 보정값 검증)
- 표준 OBD-II / 현대 HEV 확장 PID 디코딩 (assets/obd_pids.json 그대로 사용)
- 헤더 필터링, 무응답/오류 응답 처리, nullWhenZero 안전 가드
실행: python3 tools/test_elm327.py
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JSON_PATH = os.path.join(ROOT, "app", "src", "main", "assets", "obd_pids.json")

NON_DATA_PREFIXES = (
    "SEARCHING", "BUS INIT", "UNABLE TO CONNECT", "CAN ERROR", "STOPPED",
    "NO DATA", "ERROR", "OK", "?", "AT ", "ELM327", "VOLTAGE", "BUS BUSY",
)


def is_hex(s):
    return bool(s) and all(c in "0123456789ABCDEF" for c in s)


def parse_hex_bytes(body):
    hx = "".join(c for c in body if c in "0123456789ABCDEF")
    n = len(hx) // 2
    return bytes(int(hx[i * 2:i * 2 + 2], 16) for i in range(n))


def is_non_data(line):
    if line.startswith(NON_DATA_PREFIXES):
        return True
    for ch in line:
        if ch != " " and ch not in "0123456789ABCDEF":
            return True
    return False


def parse(raw, request_header=None):
    out = []
    pending = {}
    text = raw.upper().replace(">", "\n").replace("\r", "\n")
    for raw_line in text.split("\n"):
        line = raw_line.strip()
        if not line:
            continue
        if is_non_data(line):
            continue
        header = None
        body = line
        first_space = line.find(" ")
        first_token = line[:first_space] if first_space > 0 else line
        if len(first_token) == 3 and is_hex(first_token):
            header = int(first_token, 16)
            body = line[first_space + 1:].strip() if first_space > 0 else ""
        elif first_space < 0 and len(first_token) > 3 and is_hex(first_token):
            h = first_token[:3]
            if is_hex(h):
                header = int(h, 16)
                body = first_token[3:]
        data = parse_hex_bytes(body)
        if not data:
            continue
        if header is None:
            out.append((None, data))
            continue
        key = format(header, "X")
        pci = data[0]
        ptype = pci >> 4
        if ptype == 0:
            ln = pci & 0x0F
            if ln <= 0 or len(data) - 1 < ln:
                continue
            out.append((header, data[1:1 + ln]))
            pending.pop(key, None)
        elif ptype == 1:
            if len(data) < 2:
                continue
            ln = ((pci & 0x0F) << 8) | data[1]
            if ln <= 0:
                continue
            buf = bytearray(data[2:])
            pending[key] = [ln, buf]
            if len(buf) >= ln:
                out.append((header, bytes(buf[:ln])))
                pending.pop(key, None)
        elif ptype == 2:
            if key not in pending:
                continue
            ln, buf = pending[key]
            buf.extend(data[1:])
            if len(buf) >= ln:
                out.append((header, bytes(buf[:ln])))
                pending.pop(key, None)
        else:
            b0 = data[0]
            if b0 in (0x41, 0x61, 0x62, 0x49, 0x7F):
                out.append((header, data))
    return out


def matches_header(request_header, ecu):
    if ecu is None:
        return True
    if not request_header:
        return True
    req = int(request_header.replace("0X", "").strip(), 16)
    if req == 0x7DF:
        return 0x7E8 <= ecu <= 0x7EF
    if 0x7E0 <= req <= 0x7E7:
        return ecu == req + 8
    return ecu == req


def read_raw(decoder, b, off):
    if decoder == "u8":
        return None if off >= len(b) else float(b[off] & 0xFF)
    if decoder == "s8":
        return None if off >= len(b) else float(b[off] - 256 if b[off] >= 128 else b[off])
    if decoder in ("u16be", "s16be"):
        if off + 1 >= len(b):
            return None
        u = ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF)
        if decoder == "s16be" and u >= 0x8000:
            u -= 0x10000
        return float(u)
    if decoder in ("u16le", "s16le"):
        if off + 1 >= len(b):
            return None
        u = ((b[off + 1] & 0xFF) << 8) | (b[off] & 0xFF)
        if decoder == "s16le" and u >= 0x8000:
            u -= 0x10000
        return float(u)
    if decoder in ("u32be", "s32be"):
        if off + 3 >= len(b):
            return None
        u = ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF)
        if decoder == "s32be" and u >= 0x80000000:
            u -= 0x100000000
        return float(u)
    if decoder in ("f32be", "f32le"):
        import struct
        if off + 3 >= len(b):
            return None
        chunk = b[off:off + 4]
        return float(struct.unpack(">f" if decoder == "f32be" else "<f", chunk)[0])
    return None


def decode_payload(src, payload):
    pid_hex = src.get("respPid", "").replace(" ", "").upper()
    pid_bytes = bytes.fromhex(pid_hex) if pid_hex else b""
    prefix = 1 + len(pid_bytes)
    if not payload:
        return None
    if (payload[0] & 0xFF) != int(src.get("service", "00"), 16):
        return None
    for i, pb in enumerate(pid_bytes):
        if 1 + i >= len(payload) or payload[1 + i] != pb:
            return None
    start = prefix + int(src.get("offset", 0))
    if start < 0 or start >= len(payload):
        return None
    raw = read_raw(src.get("decoder", "u8").lower(), payload, start)
    if raw is None:
        return None
    # Kotlin PidConfig.decodePayload 와 동일: raw 0x00 이면 미수신(null) 처리
    if src.get("nullWhenZero", False) and raw == 0.0:
        return None
    v = raw
    mask = int(src.get("mask", -1))
    shift = int(src.get("shift", 0))
    if mask != -1 or shift > 0:
        iv = int(raw) & 0xFFFFFFFF
        iv >>= shift
        if mask != -1:
            iv &= mask
        v = float(iv)
    v = v * float(src.get("scale", 1.0)) + float(src.get("bias", 0.0))
    # v1.4.1: PidConfig.kt 와 동일 — min/max 범위 밖이면 이상치로 보고 None(다음 소스로 폴백)
    if v != v or v in (float("inf"), float("-inf")):
        return None
    lo = src.get("min")
    hi = src.get("max")
    if lo is not None and v < float(lo):
        return None
    if hi is not None and v > float(hi):
        return None
    return v


def iso_tp_frames(ecu_hex, payload, pad=0xAA):
    """payload를 ELM327 AT H1 + AT CAF1 출력 형식(헤더 + PCI)의 프레임 문자열 목록으로 만든다."""
    n = len(payload)
    lines = []
    if n <= 7:
        frame = bytes([n]) + payload
        frame = frame + bytes([pad]) * (8 - len(frame))
        lines.append(ecu_hex + " " + " ".join(f"{x:02X}" for x in frame))
        return lines
    first_len = ((n >> 8) & 0x0F)
    frame = bytes([0x10 | first_len, n & 0xFF]) + payload[:6]
    lines.append(ecu_hex + " " + " ".join(f"{x:02X}" for x in frame))
    rest = payload[6:]
    seq = 1
    while rest:
        chunk = rest[:7]
        f = bytes([0x20 | (seq & 0x0F)]) + chunk
        if len(f) < 8:
            f = f + bytes([pad]) * (8 - len(f))
        lines.append(ecu_hex + " " + " ".join(f"{x:02X}" for x in f))
        rest = rest[7:]
        seq += 1
    return lines


def load_cfg():
    with open(JSON_PATH, encoding="utf-8") as f:
        return json.load(f)


CFG = load_cfg()
METRICS = {m["id"]: m for m in CFG["metrics"]}


def metric_value(metric_id, raw, request_header=None):
    """ObdManager.pollOnce의 소스 순차 시도(활성 소스 1개 선택)를 흉내낸다."""
    m = METRICS[metric_id]
    msgs = parse(raw, request_header)
    for src in m["sources"]:
        if src.get("type") != "obd":
            continue
        header = src.get("header") or "7DF"
        ordered = sorted(msgs, key=lambda mp: 0 if mp[0] == 0x7E8 else 1)
        for ecu, payload in ordered:
            if not matches_header(header, ecu):
                continue
            v = decode_payload(src, payload)
            if v is not None:
                return v
    return None


def approx(a, b, tol=1e-6):
    assert a is not None, f"expected {b}, got None"
    assert abs(a - b) <= tol, f"expected {b}, got {a}"


# ----------------------------------------------------------------------------
# 2026-12-31 실차 RAW 진단 스캔 원문 (그랜저 IG HEV 2020 G4KK, Vgate iCar Pro 2S)
# ----------------------------------------------------------------------------
RAW_7E4_2101 = "\r".join([
    "7EC103D6101FFFFFFFF",
    "7EC2162119415E00300",
    "7EC22190A4E12121212",
    "7EC236940C2000EB738",
    "7EC24B72700008A0006",
    "7EC251F4000061E6C00",
    "7EC2601A20500019293",
    "7EC2701061BA26D0107",
    "7EC280000000003E800",
]) + "\r\r>"

RAW_7E4_019A = "\r".join([
    "7EC1008419A070041F1",
    "7EC2100190000000000",
]) + "\r\r>"

RAW_7E3_2101 = "\r".join([
    "7EB10146101FF010000",
    "7EB216000600A672936",
    "7EB220000004A047C36",
]) + "\r\r>"

RAW_7E1_2201A0 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000000D0000",
    "7E9220000004E000000",
    "7E923000000000000FF",
    "7E924F0C0F300000000",
    "7E9250000008ACD91E6",
    "7E92674DE8ACC0000AA",
]) + "\r\r>"

# v1.3: 2026-12-31 11:23~11:26 추가 실차 스캔 5회의 7E1 | 22 01 A0 응답 (P/R/N/D 학습용)
RAW_7E1_2201A0_1123 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000000D0000",
    "7E9220000004F0D3900",
    "7E923000000070E00FF",
    "7E924F0C0F300000000",
    "7E9250000008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

RAW_7E1_2201A0_1124 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000000D0000",
    "7E92200000050121F00",
    "7E923000000050101FF",
    "7E924F1C0F300000000",
    "7E9250000008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

RAW_7E1_2201A0_1125_40 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000000D0000",
    "7E92200000050121F00",
    "7E923000000050101FF",
    "7E924F1C0F300000000",
    "7E9250000008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

RAW_7E1_2201A0_1125_57 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000000D0000",
    "7E9220000004F121F00",
    "7E923000000050101FF",
    "7E924F1C0F300000000",
    "7E9250000008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

RAW_7E1_2201A0_1126 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E921800000010D0001",
    "7E922860073500D3900",
    "7E923000000070E00FF",
    "7E924F0C0F300018501",
    "7E9258500008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

# v1.4.3: 2026-12-31 11:50:36 실차 스캔의 7E1 | 22 01 A0 응답 (R 서행 — pt[28:30]=0x025D=605)
RAW_7E1_2201A0_1150 = "\r".join([
    "7E9102F6201A0FF3FDF",
    "7E92180000001000002",
    "7E9225F00B34F0D3900",
    "7E923000000070E00FF",
    "7E924F0C0F300025D02",
    "7E9255D00008ACD91E6",
    "7E92674DE8E661111AA",
]) + "\r\r>"

# v1.4: 5개 실차 스캔(10:32 / 11:23 / 11:24 / 11:26 / 12:14)의 7E4 21 01 응답 중 11:26 · 12:14 프레임
RAW_7E4_2101_1126 = "\r".join([
    "7EC103D6101FFFFFFFF",
    "7EC215E119415E00300",
    "7EC22270A2612111112",
    "7EC23AA4062000FB421",
    "7EC24B42700008A0006",
    "7EC251F4900061E7700",
    "7EC2601A20700019296",
    "7EC27010622FA6D0103",
    "7EC280007000003E800",
]) + "\r\r>"

RAW_7E4_2101_1214 = "\r".join([
    "7EC103D6101FFFFFFFF",
    "7EC2148119415AD0300",
    "7EC221A0A0713131314",
    "7EC23704037000FB238",
    "7EC24B22700008A0006",
    "7EC251F5400061E8900",
    "7EC2601A20A00019299",
    "7EC27010628176D0100",
    "7EC280000000003E800",
]) + "\r\r>"

# v1.4: 12:14 스캔의 7E3 21 01 응답 — pm[8]=0x64(100)-40=60.0 °C (Torque Pro 실측 60.0 °C 와 일치)
RAW_7E3_2101_1214 = "\r".join([
    "7EB10146101FF010000",
    "7EB2160006049645236",
    "7EB2200000043046836",
]) + "\r\r>"

# v1.3 백업 기록용: 1126 스캔의 7E3 21 01 응답 — 기존 소스 pm[11:13] 은 0x00F4=244 (실제 389 RPM 과 불일치)
RAW_7E3_2101_1126 = "\r".join([
    "7EB10146101FF010000",
    "7EB216000606D650736",
    "7EB2200F4063F044B36",
]) + "\r\r>"

# v1.4.2: 2026-12-31 12:38 실차 스캔의 7E3 | 21 02 응답 (59바이트, 16진 2프레임째 "7EB210000000000001B" 는 PCI 21 + 데이터 00..1B)
RAW_7E3_2102_1238 = "\r".join([
    "7EB103B6102FFFFFF0F",
    "7EB210000000000001B",
    "7EB2200170CFEFFFEFF",
    "7EB23F0090500000000",
    "7EB24D504CDABC2CD02",
    "7EB250037FC03002FF2",
    "7EB2600000000000000",
    "7EB2700000000000000",
    "7EB280000F80C000000",
]) + "\r\r>"


def decode_gear(pt20, pt21):
    """Elm327Parser.decodeGear 의 파이썬 포팅 (v1.3.1 실차 확정 매핑)."""
    a = int(pt20) & 0xFF
    b = int(pt21) & 0xFF
    if a == 0x00:
        return "P"
    if a == 0x07:
        return "R"
    if a == 0x06:
        return "N"
    if a == 0x05:
        return f"D{b}" if 1 <= b <= 8 else "D"
    return f"{a:X}/{b:X}"


def gear_raw(pt20, pt21):
    """7E1 22 01 A0 응답(47바이트 payload)을 pt[20]/pt[21] 만 지정해 합성한다."""
    data = bytearray(44)
    data[13] = 0x4E          # atfTemp 38.0 °C
    data[20] = int(pt20) & 0xFF
    data[21] = int(pt21) & 0xFF
    payload = bytes.fromhex("62 01 A0") + bytes(data)
    return "\r".join(iso_tp_frames("7E9", payload)) + "\r>"


def motor_rpm_raw(raw16):
    """7E1 22 01 A0 응답의 pt[28:30] 만 지정해 합성한다 (v1.4.3 모터회전수 ×0.25 검증용)."""
    data = bytearray(44)
    data[28:30] = int(raw16).to_bytes(2, "big")
    payload = bytes.fromhex("62 01 A0") + bytes(data)
    raw = "\r".join(iso_tp_frames("7E9", payload)) + "\r>"
    return metric_value("motorRpm", raw, "7E1")


def gear_text(raw, request_header="7E1"):
    a = metric_value("gearSelector", raw, request_header)
    b = metric_value("gearNumber", raw, request_header)
    if a is None or b is None:
        return None
    return decode_gear(a, b)


TESTS = []


def test(fn):
    TESTS.append(fn)
    return fn


@test
def t_standard_single_frame_with_header():
    raw = "7E8 04 41 0C 1A F8\r\r>"
    msgs = parse(raw, "7DF")
    assert len(msgs) == 1 and msgs[0][0] == 0x7E8
    assert msgs[0][1] == bytes.fromhex("41 0C 1A F8")
    approx(metric_value("engineRpm", raw, "7DF"), 1726.0)


@test
def t_coolant_and_load_and_fuel():
    approx(metric_value("coolantTemp", "7E8 03 41 05 7B\r>", "7DF"), 83.0)
    approx(metric_value("engineLoad", "7E8 03 41 04 80\r>", "7DF"), 128 * 100 / 255)
    approx(metric_value("fuelPercent", "7E8 03 41 2F 80\r>", "7DF"), 128 * 100 / 255)
    # 65L 탱크 환산
    fuel_pct = metric_value("fuelPercent", "7E8 03 41 2F 80\r>", "7DF")
    approx(fuel_pct / 100.0 * 65.0, 32.62745098, 1e-4)


@test
def t_control_module_voltage_and_atrv_source_index():
    # AT RV 는 atrv 소스(0번)라서 이 함수로는 계산되지 않는다: obd 소스(01 42)만 직접 검증
    raw = "7E8 04 41 42 35 84\r>"
    msgs = parse(raw, "7DF")
    v = decode_payload(METRICS["batteryVoltage"]["sources"][1], msgs[0][1])
    approx(v, 13.7, 1e-6)


@test
def t_real_7E4_2101_bms_current_voltage():
    # 실차 원문: 7EC 10 3D 61 01 ... = 61바이트 (61 01 + 59데이터)
    msgs = parse(RAW_7E4_2101, "7E4")
    assert len(msgs) == 1
    assert msgs[0][0] == 0x7EC and len(msgs[0][1]) == 61
    payload = msgs[0][1]
    assert payload[:2] == bytes.fromhex("61 01")
    # p = 61 01 뒤 데이터: p[4]=0x62(SOC 49%), p[10:12]=0x0019 -> +2.5 A, p[12:14]=0x0A4E -> 263.8 V
    assert payload[2 + 4] == 0x62
    assert payload[2 + 10:2 + 12] == bytes.fromhex("00 19")
    assert payload[2 + 12:2 + 14] == bytes.fromhex("0A 4E")
    approx(metric_value("packCurrent", RAW_7E4_2101, "7E4"), 2.5, 1e-9)
    approx(metric_value("packVoltage", RAW_7E4_2101, "7E4"), 263.8, 1e-9)
    # v1.2: 같은 7E4 21 01 응답의 p[5:7]=0x1194(4500)/100=45.0 kW, p[7:9]=0x15E0(5600)/100=56.0 kW
    assert payload[2 + 4] == 0x62
    assert payload[2 + 5:2 + 7] == bytes.fromhex("11 94")
    assert payload[2 + 7:2 + 9] == bytes.fromhex("15 E0")
    approx(metric_value("availChargeKw", RAW_7E4_2101, "7E4"), 45.0, 1e-9)
    approx(metric_value("availDischargeKw", RAW_7E4_2101, "7E4"), 56.0, 1e-9)
    # v1.0 오독 원인: BMS p[51:53]=0x0107(263)을 motorRpm으로 읽음(화면 267).
    # v1.1에서 motorRpm은 7E3 21 01만 사용 → 7E4 응답으로는 값이 나오면 안 된다.
    assert metric_value("motorRpm", RAW_7E4_2101, "7E4") is None


@test
def t_v14_soc_pct_from_bms_p4():
    # v1.4: 배터리 잔량(SOC %) = 7E4 | 21 01 응답 p[4] u8 × 0.5 (p = 61 01 뒤 데이터)
    assert len(METRICS["socPct"]["sources"]) == 1
    s = METRICS["socPct"]["sources"][0]
    assert (s["header"], s["cmd"], s["service"], s["respPid"], s["offset"], s["decoder"]) == \
        ("7E4", "21 01", "61", "01", 4, "u8"), s
    assert float(s["scale"]) == 0.5 and float(s.get("bias", 0.0)) == 0.0
    assert METRICS["socPct"]["unit"] == "%"
    # 5개 실차 스캔 중 단위 테스트용 프레임: 10:32 0x62(98)=49.0%, 11:26 0x5E(94)=47.0%, 12:14 0x48(72)=36.0%
    assert parse(RAW_7E4_2101, "7E4")[0][1][2 + 4] == 0x62
    assert parse(RAW_7E4_2101_1126, "7E4")[0][1][2 + 4] == 0x5E
    assert parse(RAW_7E4_2101_1214, "7E4")[0][1][2 + 4] == 0x48
    approx(metric_value("socPct", RAW_7E4_2101, "7E4"), 49.0, 1e-9)
    approx(metric_value("socPct", RAW_7E4_2101_1126, "7E4"), 47.0, 1e-9)
    approx(metric_value("socPct", RAW_7E4_2101_1214, "7E4"), 36.0, 1e-9)
    # 추가 통신 0회: 전류·전압·가용전력과 같은 (7E4, 21 01) 응답을 respCache 로 공유
    shared = set()
    for mid in ("packCurrent", "packVoltage", "socPct", "availChargeKw", "availDischargeKw"):
        for src in METRICS[mid]["sources"]:
            if src.get("cmd") == "21 01":
                shared.add((src["header"], src["cmd"]))
    assert shared == {("7E4", "21 01")}, shared
    # 7E4 01 9A 에는 SOC 자리가 없다 → 이 응답만으로는 값이 나오면 안 된다
    assert metric_value("socPct", RAW_7E4_019A, "7E4") is None
    assert metric_value("socPct", "7EC 03 7F 21 11\r>", "7E4") is None
    assert metric_value("socPct", "7EC 04 61 01 00 FF 11\r>", "7E4") is None
    # 합성: p[4]=0x50(80) → 40.0%
    data = bytearray(40)
    data[4] = 0x50
    payload = bytes.fromhex("61 01") + bytes(data)
    raw = "\r".join(iso_tp_frames("7EC", payload)) + "\r>"
    approx(metric_value("socPct", raw, "7E4"), 40.0, 1e-9)


@test
def t_v14_motor_temp_pm8_variable():
    # v1.4: 모터온도 폴백 소스 = 7E3 21 01 pm[8]-40 (5개 스캔에서 실제 변동)
    # v1.4.1: 1순위가 7E3 21 02(p[15] s8)로 바뀌고, 이 7E3 21 01은 2순위(폴백)로 유지된다.
    srcs = METRICS["motorTemp"]["sources"]
    assert len(srcs) == 2, len(srcs)
    mt = srcs[1]
    assert (mt["header"], mt["cmd"], mt["service"], mt["respPid"], mt["offset"], mt["decoder"], mt["bias"]) == \
        ("7E3", "21 01", "61", "01", 8, "u8", -40), mt
    # 1순위(7E3 21 02) 응답이 없는 7E3 21 01 원문만 넣으면 폴백으로 읽힌다
    # 10:32 pm[8]=0x67(103)=63.0 → 11:26 pm[8]=0x65(101)=61.0 → 12:14 pm[8]=0x64(100)=60.0 °C
    approx(metric_value("motorTemp", RAW_7E3_2101, "7E3"), 63.0, 1e-9)
    approx(metric_value("motorTemp", RAW_7E3_2101_1126, "7E3"), 61.0, 1e-9)
    approx(metric_value("motorTemp", RAW_7E3_2101_1214, "7E3"), 60.0, 1e-9)
    # pm[4]·pm[6]은 세 스캔 모두 0x60(56.0 °C) 고정 → 상수(센서 아님)
    for raw in (RAW_7E3_2101, RAW_7E3_2101_1126, RAW_7E3_2101_1214):
        p = parse(raw, "7E3")[0][1]
        assert p[2 + 4] == 0x60 and p[2 + 6] == 0x60
    # 7F 응답만 있으면 값이 없다
    assert metric_value("motorTemp", "7EB 03 7F 22 12\r>", "7E3") is None


def motor_temp_2102_raw(value_byte, extra=""):
    """7E3 | 21 02 합성 응답: payload = '61 02' + p(57바이트), p[12] = u8 × 2.0 °C (v1.4.2)."""
    data = bytearray(57)
    data[12] = int(value_byte) & 0xFF
    payload = bytes.fromhex("61 02") + bytes(data)
    raw = "\r".join(iso_tp_frames("7EB", payload))
    if extra:
        raw += "\r" + extra
    return raw + "\r>"


@test
def t_v142_motor_temp_2102_p12_u8_x2_and_fallback():
    # v1.4.2: 모터온도 1순위 = 7E3 | 21 02 응답 p[12] u8 × 2.0 + 0.0 (p = 61 02 뒤 데이터)
    srcs = METRICS["motorTemp"]["sources"]
    assert len(srcs) == 2, len(srcs)
    p1 = srcs[0]
    assert (p1["header"], p1["cmd"], p1["service"], p1["respPid"], p1["offset"], p1["decoder"]) == \
        ("7E3", "21 02", "61", "02", 12, "u8"), p1
    assert float(p1.get("scale", 1.0)) == 2.0 and float(p1.get("bias", 0.0)) == 0.0
    assert p1.get("min") == -40 and p1.get("max") == 200
    # 2순위 폴백 = 기존 7E3 21 01 pm[8]-40
    p2 = srcs[1]
    assert (p2["header"], p2["cmd"], p2["service"], p2["respPid"], p2["offset"], p2["decoder"], p2["bias"]) == \
        ("7E3", "21 01", "61", "01", 8, "u8", -40), p2

    # 12:38 실차 프레임: p[12]=0x17(23) → 23 × 2 = 46.0 °C, p[13]=0x0C(12) 는 MCU(인버터) 온도 후보
    msgs = parse(RAW_7E3_2102_1238, "7E3")
    assert len(msgs) == 1 and msgs[0][0] == 0x7EB and len(msgs[0][1]) == 59
    payload = msgs[0][1]
    assert payload[:2] == bytes.fromhex("61 02")
    assert payload[2 + 12] == 0x17 and payload[2 + 13] == 0x0C
    approx(metric_value("motorTemp", RAW_7E3_2102_1238, "7E3"), 46.0, 1e-9)
    # v1.4.1 이 읽던 p[15]=0xFF 는 s8 -1 → 화면 "-1.0 °C" 오독의 원인 (기록)
    assert int.from_bytes(payload[2 + 15:2 + 16], "big", signed=True) == -1

    # 합성: u8 × 2 → 0x00=0.0, 0x17=46.0, 0x64(100)=200.0(상한 경계)
    approx(metric_value("motorTemp", motor_temp_2102_raw(0x00), "7E3"), 0.0, 1e-9)
    approx(metric_value("motorTemp", motor_temp_2102_raw(0x17), "7E3"), 46.0, 1e-9)
    approx(metric_value("motorTemp", motor_temp_2102_raw(0x64), "7E3"), 200.0, 1e-9)
    # 128 이상(0x80→256 °C)은 max 200 밖이라 거부 → 폴백 없으면 None
    assert decode_payload(p1, bytes.fromhex("61 02") + bytes(12) + bytes([0x80]) + bytes(44)) is None
    assert metric_value("motorTemp", motor_temp_2102_raw(0x80), "7E3") is None
    assert metric_value("motorTemp", motor_temp_2102_raw(0xC0), "7E3") is None
    # 폴백: 범위 밖 21 02 + 21 01(pm[8]=0x64 → 60.0) 이 함께 있으면 21 01 값 60.0 을 쓴다
    fb1214 = RAW_7E3_2101_1214.replace("\r\r>", "")
    approx(metric_value("motorTemp", motor_temp_2102_raw(0xC0, fb1214), "7E3"), 60.0, 1e-9)
    # NO DATA / 7F 미지원 / 파싱 실패(짧은 응답) 도 폴백
    approx(metric_value("motorTemp", "NO DATA\r" + fb1214 + "\r>", "7E3"), 60.0, 1e-9)
    approx(metric_value("motorTemp", "7EB 03 7F 21 12\r" + fb1214 + "\r>", "7E3"), 60.0, 1e-9)
    assert metric_value("motorTemp", "NO DATA\r\r>", "7E3") is None
    assert metric_value("motorTemp", "7EB 03 7F 21 12\r>", "7E3") is None
    # 파싱 실패: p[12] 까지 없는 짧은 21 02 응답 → None → 폴백 없으면 None
    short_2102 = "\r".join(iso_tp_frames("7EB", bytes.fromhex("61 02") + bytes(10))) + "\r>"
    assert metric_value("motorTemp", short_2102, "7E3") is None
    # 1순위 응답이 정상이면 21 01 응답이 함께 있어도 1순위 값이 우선
    both = motor_temp_2102_raw(0x17, fb1214)  # 46.0 vs 폴백 60.0
    approx(metric_value("motorTemp", both, "7E3"), 46.0, 1e-9)


@test
def t_v142_diagnostics_41_probes():
    # v1.4.2: 중복이던 마지막 7E2|21 01 제거(20번째에 이미 존재) 후 7DF|01 05(냉각수온)·7DF|01 46(외기온) 추가 = 41개
    diag = CFG["diagnostics"]
    assert len(diag) == 41, len(diag)
    assert len(set(diag)) == 41, [d for d in set(diag) if diag.count(d) > 1]
    assert diag.count("7E2|21 01") == 1, diag.count("7E2|21 01")
    assert diag.index("7E2|21 01") == 19, diag.index("7E2|21 01")   # 20번째(0-based 19)에 한 번만
    assert diag[-5:] == ["7E3|22 E0 01", "7E3|22 E0 03", "7E2|21 02", "7DF|01 05", "7DF|01 46"], diag[-5:]
    assert diag[-2:] == ["7DF|01 05", "7DF|01 46"], diag[-2:]
    # 7E3/7E2 프로브(21 02·21 03·22 E0 01·22 E0 03·7E2 21 02)는 그대로 유지된다
    for must in ("7E3|21 02", "7E3|21 03", "7E3|22 E0 01", "7E3|22 E0 03", "7E2|21 02"):
        assert must in diag, must
    # 기존 앞부분(0..33)은 그대로
    assert diag[0] == "AT I" and diag[2] == "AT DP" and diag[33] == "7E4|22 E0 02"


@test
def t_v142_coolant_probe_matches_metric():
    # 7DF|01 05(냉각수온) 는 이미 coolantTemp 소스와 같은 명령이다 (41개 목록에 한 번만 들어간다)
    ct = METRICS["coolantTemp"]["sources"][0]
    assert (ct["header"], ct["cmd"], ct["service"], ct["respPid"], ct["offset"], ct["decoder"], ct["bias"]) == \
        ("7DF", "01 05", "41", "05", 0, "u8", -40), ct
    assert CFG["diagnostics"].count("7DF|01 05") == 1
    approx(metric_value("coolantTemp", "7E8 03 41 05 7B\r>", "7DF"), 83.0, 1e-9)
    # 외기온 7DF|01 46 은 표준 PID(41 46 + A - 40) 지만 화면 항목은 없다 → 스캔 목록에만 1회 추가
    assert CFG["diagnostics"].count("7DF|01 46") == 1
    assert all(m["id"] != "ambientTemp" for m in CFG["metrics"])



@test
def t_v12_avail_power_no_extra_communication():
    # v1.2: 가용전력 2항목은 전류·전압과 같은 7E4 | 21 01 응답에서 추가 통신 0회로 읽는다
    keys = set()
    for mid in ("packCurrent", "packVoltage", "availChargeKw", "availDischargeKw"):
        for src in METRICS[mid]["sources"]:
            keys.add((src["header"], src["cmd"]))
    assert ("7E4", "21 01") in keys
    for mid in ("availChargeKw", "availDischargeKw"):
        assert len(METRICS[mid]["sources"]) == 1
        s = METRICS[mid]["sources"][0]
        assert (s["header"], s["cmd"], s["service"], s["respPid"], s["decoder"], s["scale"]) == \
            ("7E4", "21 01", "61", "01", "u16be", 0.01), s
    assert METRICS["availChargeKw"]["sources"][0]["offset"] == 5
    assert METRICS["availDischargeKw"]["sources"][0]["offset"] == 7
    # 7E4 01 9A 에는 가용전력 자리가 없다 → 이 응답만으로는 값이 나오면 안 된다
    assert metric_value("availChargeKw", RAW_7E4_019A, "7E4") is None
    assert metric_value("availDischargeKw", RAW_7E4_019A, "7E4") is None
    # 미지원/오류 응답, 짧은 응답은 None (0 kW 같은 가짜 값 금지)
    assert metric_value("availChargeKw", "7EC 03 7F 21 11\r>", "7E4") is None
    assert metric_value("availDischargeKw", "7EC 03 7F 21 11\r>", "7E4") is None
    assert metric_value("availChargeKw", "7EC 04 61 01 00 FF 11\r>", "7E4") is None
    # 값이 있으면 0x0000 도 그대로 0.0 kW 로 읽히는지(offset 경계) 확인
    data = bytearray(40)
    data[5:7] = bytes.fromhex("0B B8")   # 3000 -> 30.00 kW
    data[7:9] = bytes.fromhex("10 68")   # 4200 -> 42.00 kW
    payload = bytes.fromhex("61 01") + bytes(data)
    raw = "\r".join(iso_tp_frames("7EC", payload)) + "\r>"
    approx(metric_value("availChargeKw", raw, "7E4"), 30.0, 1e-9)
    approx(metric_value("availDischargeKw", raw, "7E4"), 42.0, 1e-9)


@test
def t_real_7E4_019A_cross_check_current_voltage():
    msgs = parse(RAW_7E4_019A, "7E4")
    assert msgs[0][0] == 0x7EC and len(msgs[0][1]) == 8
    assert msgs[0][1] == bytes.fromhex("41 9A 07 00 41 F1 00 19")
    # b[2]=0x07,b[3]=0x00 은 지원 비트맵(전압 아님). b[4:6]=0x41F1/64=263.765625 V, b[6:8]=0x0019 -> +2.5 A
    approx(metric_value("packCurrent", RAW_7E4_019A, "7E4"), 2.5, 1e-9)
    approx(metric_value("packVoltage", RAW_7E4_019A, "7E4"), 263.765625, 1e-6)


@test
def t_real_7E3_2101_mcu_motor_temp_and_rpm():
    msgs = parse(RAW_7E3_2101, "7E3")
    assert len(msgs) == 1 and msgs[0][0] == 0x7EB
    payload = msgs[0][1]
    assert len(payload) == 20
    assert payload[:6] == bytes.fromhex("61 01 FF 01 00 00")  # 앞 4바이트 pm[0..3]은 고정 필러
    # v1.4: pm[4]·pm[6]은 5개 스캔 내내 0x60(56.0 °C) 고정(상수) — 센서값이 아님
    assert payload[2 + 4] == 0x60 and payload[2 + 6] == 0x60
    # v1.4: 모터온도는 pm[8] — 10:32 스캔 pm[8]=0x67(103)-40=63.0 °C
    assert payload[2 + 8] == 0x67
    approx(metric_value("motorTemp", RAW_7E3_2101, "7E3"), 63.0, 1e-9)
    # v1.3: 모터회전수는 7E1 22 01 A0 로 옮겼으므로 7E3 응답으로는 값이 나오면 안 된다 (기존 pm[11:13] 소스 폐기)
    assert metric_value("motorRpm", RAW_7E3_2101, "7E3") is None


@test
def t_real_7E1_2201A0_tcu_atf_temp_and_gear():
    msgs = parse(RAW_7E1_2201A0, "7E1")
    assert len(msgs) == 1 and msgs[0][0] == 0x7E9
    payload = msgs[0][1]
    assert len(payload) == 47
    assert payload[:3] == bytes.fromhex("62 01 A0")
    # pt = 62 01 A0 뒤 데이터: pt[13]=0x4E(78)-40=38.0 °C
    assert payload[3 + 13] == 0x4E
    assert payload[3 + 10] == 0x00  # v1.0이 읽던 자리(-40.0 °C 오표시)
    approx(metric_value("atfTemp", RAW_7E1_2201A0, "7E1"), 38.0, 1e-9)
    # v1.3: 기어는 pt[20]·pt[21] 기반 — 1032_P는 둘 다 0x00 -> P
    assert payload[3 + 17] == 0x00  # 기존 pt[17]은 6개 스캔 전부 0x00 (P 고정 원인)
    assert payload[3 + 20] == 0x00 and payload[3 + 21] == 0x00
    assert gear_text(RAW_7E1_2201A0) == "P"
    gn = decode_payload(METRICS["gearNumber"]["sources"][0], payload)
    approx(gn, 0.0)


@test
def t_v13_motor_rpm_from_tcu_1126():
    # v1.3: 모터회전수 기본 소스 = 7E1 | 22 01 A0 pt[28:30] uint16 big-endian
    # v1.4.3: scale 0.25 (÷4) — 1126 raw 0x0185=389 × 0.25 = 97.25 RPM
    assert len(METRICS["motorRpm"]["sources"]) == 1
    mr = METRICS["motorRpm"]["sources"][0]
    assert (mr["header"], mr["cmd"], mr["service"], mr["respPid"], mr["offset"], mr["decoder"]) == \
        ("7E1", "22 01 A0", "62", "01A0", 28, "u16be"), mr
    assert float(mr.get("scale", 1.0)) == 0.25
    # 1126 실제 프레임: pt[28:30]=0x0185=389 → ×0.25 = 97.25 RPM (pt[9:11]=0x0186=390 동반 변화)
    msgs = parse(RAW_7E1_2201A0_1126, "7E1")
    payload = msgs[0][1]
    assert payload[:3] == bytes.fromhex("62 01 A0") and len(payload) == 47
    assert payload[3 + 28:3 + 30] == bytes.fromhex("01 85")
    assert payload[3 + 9:3 + 11] == bytes.fromhex("01 86")
    approx(metric_value("motorRpm", RAW_7E1_2201A0_1126, "7E1"), 97.25, 1e-9)
    # 1032_P / 1123 / 1124 / 1125_40 / 1125_57 은 0
    for raw in (RAW_7E1_2201A0, RAW_7E1_2201A0_1123, RAW_7E1_2201A0_1124,
                RAW_7E1_2201A0_1125_40, RAW_7E1_2201A0_1125_57):
        approx(metric_value("motorRpm", raw, "7E1"), 0.0, 1e-9)
    # 1126 7E3 pm[11:13]=0x00F4=244 는 실제 389와 달라서 폐기한 것 (백업 기록)
    p3 = parse(RAW_7E3_2101_1126, "7E3")[0][1]
    assert int.from_bytes(p3[2 + 11:2 + 13], "big", signed=True) == 244
    assert metric_value("motorRpm", RAW_7E3_2101_1126, "7E3") is None
    # P 정차 스캔(1032_P)의 7E3 pm[11:13] 은 0
    p3p = parse(RAW_7E3_2101, "7E3")[0][1]
    assert int.from_bytes(p3p[2 + 11:2 + 13], "big", signed=True) == 0
    # 추가 통신 0회: atfTemp·기어와 같은 (7E1, 22 01 A0) 응답을 respCache 로 공유
    shared = set()
    for mid in ("atfTemp", "gearSelector", "gearNumber", "motorRpm"):
        for src in METRICS[mid]["sources"]:
            shared.add((src["header"], src["cmd"]))
    assert shared == {("7E1", "22 01 A0")}, shared


@test
def t_v143_motor_rpm_scale_025_div4():
    # v1.4.3: 2026-12-31 13:41 실차 사진 2장으로 TCU 7E1 22 01 A0 pt[28:30] 스케일 = 0.25 (÷4) 확정
    #   D1 가속(엔진부하 71%): raw 6875 × 0.25 = 1718.75 RPM ≈ 엔진 1737 RPM (오차 ~1%)
    #   D1 감속/분리(엔진부하 0%): raw 3655 × 0.25 = 913.75 RPM (엔진 아이들 608 RPM, 클러치 분리)
    mr = METRICS["motorRpm"]["sources"][0]
    assert float(mr.get("scale", 1.0)) == 0.25 and float(mr.get("bias", 0.0)) == 0.0, mr
    assert METRICS["motorRpm"]["decimals"] == 0 and METRICS["motorRpm"]["unit"] == "RPM"
    # 11:26 R RAW: pt[28:30]=0x0185(389) → 97.25 RPM
    assert parse(RAW_7E1_2201A0_1126, "7E1")[0][1][3 + 28:3 + 30] == bytes.fromhex("01 85")
    approx(metric_value("motorRpm", RAW_7E1_2201A0_1126, "7E1"), 97.25, 1e-9)
    # 11:50 R 서행 RAW: pt[28:30]=0x025D(605) → 151.25 RPM (기어는 R: pt[20]=0x07/pt[21]=0x0E)
    p50 = parse(RAW_7E1_2201A0_1150, "7E1")[0][1]
    assert len(p50) == 47 and p50[3 + 28:3 + 30] == bytes.fromhex("02 5D")
    assert p50[3 + 20] == 0x07 and p50[3 + 21] == 0x0E
    approx(metric_value("motorRpm", RAW_7E1_2201A0_1150, "7E1"), 151.25, 1e-9)
    assert gear_text(RAW_7E1_2201A0_1150) == "R"
    # 실차 사진 2장의 화면 raw 값(수정 전 scale 1.0 표시값) → ×0.25
    approx(motor_rpm_raw(6875), 1718.75, 1e-9)
    approx(motor_rpm_raw(3655), 913.75, 1e-9)
    assert 6875 == 0x1ADB and 3655 == 0x0E47
    # D1 가속: 모터 1718.75 vs 엔진 1737 RPM (오차 약 1%)
    eng_accel = metric_value("engineRpm", "7E8 04 41 0C 1B 24\r>", "7DF")
    approx(eng_accel, 1737.0, 1e-9)
    assert abs(1718.75 - eng_accel) / eng_accel < 0.02
    # D1 감속/분리: 913.75 vs 엔진 아이들 608 RPM (클러치 분리 — 값이 다름)
    eng_idle = metric_value("engineRpm", "7E8 04 41 0C 09 80\r>", "7DF")
    approx(eng_idle, 608.0, 1e-9)
    assert abs(913.75 - eng_idle) > 100
    # 0 은 그대로 0
    approx(motor_rpm_raw(0), 0.0, 1e-9)
    # 최댓값 경계: 0xFFFF(65535) × 0.25 = 16383.75 (범위 제한 없음)
    approx(motor_rpm_raw(0xFFFF), 16383.75, 1e-9)


@test
def t_v13_gear_probe_pt20_pt21():
    # v1.3: 기어 디코더는 pt[20]&pt[21] — 둘 다 0이면 P, 그 외에는 짧은 16진 코드
    gs = METRICS["gearSelector"]["sources"][0]
    gn = METRICS["gearNumber"]["sources"][0]
    assert (gs["header"], gs["cmd"], gs["service"], gs["respPid"], gs["offset"], gs["decoder"]) == \
        ("7E1", "22 01 A0", "62", "01A0", 20, "u8"), gs
    assert (gn["header"], gn["cmd"], gn["service"], gn["respPid"], gn["offset"], gn["decoder"]) == \
        ("7E1", "22 01 A0", "62", "01A0", 21, "u8"), gn
    assert len(METRICS["gearSelector"]["sources"]) == 1
    assert len(METRICS["gearNumber"]["sources"]) == 1
    assert "map" not in gs
    # 6개 실차 스캔 그대로 (v1.3.1 확정 매핑): P / R / D1 / D1 / D1 / R
    cases = (
        (RAW_7E1_2201A0, "P", 0x00, 0x00),
        (RAW_7E1_2201A0_1123, "R", 0x07, 0x0E),
        (RAW_7E1_2201A0_1124, "D1", 0x05, 0x01),
        (RAW_7E1_2201A0_1125_40, "D1", 0x05, 0x01),
        (RAW_7E1_2201A0_1125_57, "D1", 0x05, 0x01),
        (RAW_7E1_2201A0_1126, "R", 0x07, 0x0E),
    )
    for raw, expected, b20, b21 in cases:
        payload = parse(raw, "7E1")[0][1]
        # 기존 셀렉터 pt[17]은 6개 스캔 전부 0x00 이라 P 에 고정돼 있었다
        assert payload[3 + 17] == 0x00
        assert payload[3 + 20] == b20 and payload[3 + 21] == b21
        assert metric_value("gearSelector", raw, "7E1") == float(b20)
        assert metric_value("gearNumber", raw, "7E1") == float(b21)
        assert gear_text(raw) == expected, (expected, gear_text(raw))
    # 확정 매핑 직접 검증 (v1.3.1)
    assert decode_gear(0x00, 0x00) == "P"
    assert decode_gear(0x07, 0x0E) == "R"
    assert decode_gear(0x06, 0x00) == "N"
    assert decode_gear(0x05, 0x01) == "D1"
    assert decode_gear(0x05, 0x06) == "D6"
    assert decode_gear(0x05, 0x08) == "D8"
    assert decode_gear(0x05, 0x00) == "D"
    assert decode_gear(0x05, 0x09) == "D"
    # 미지 값은 16진 코드로 유지 (M/S 수동모드 등 추후 확인용)
    assert decode_gear(0x0A, 0x02) == "A/2"
    assert decode_gear(0x04, 0x03) == "4/3"
    # 짧은/잘못된 응답은 None
    assert gear_text("7E9 03 7F 22 12\r>") is None


@test
def t_v131_gear_confirmed_n_d6_d():
    # v1.3.1: 실차 스캔에 없던 N(6/0), D6(5/6), D(5/0) 및 미지값을 합성 응답으로 검증
    for b20, b21, expected in (
        (0x00, 0x00, "P"),
        (0x07, 0x0E, "R"),
        (0x06, 0x00, "N"),
        (0x05, 0x01, "D1"),
        (0x05, 0x06, "D6"),
        (0x05, 0x08, "D8"),
        (0x05, 0x00, "D"),
        (0x05, 0x09, "D"),
        (0x0A, 0x02, "A/2"),
    ):
        raw = gear_raw(b20, b21)
        assert metric_value("gearSelector", raw, "7E1") == float(b20)
        assert metric_value("gearNumber", raw, "7E1") == float(b21)
        assert gear_text(raw) == expected, (b20, b21, expected, gear_text(raw))
    # P/R/N 은 pt[21] 이 0 이 아니어도 pt[20] 만으로 판정
    assert gear_text(gear_raw(0x07, 0x00)) == "R"
    assert gear_text(gear_raw(0x06, 0x05)) == "N"
    assert gear_text(gear_raw(0x00, 0x01)) == "P"


@test
def t_atf_nullWhenZero_guard():
    # 미션오일온도 자리(raw)가 0x00 이면 -40.0 대신 -- (None) 처리
    data = bytearray(44)
    data[13] = 0x00
    payload = bytes.fromhex("62 01 A0") + bytes(data)
    raw = "\r".join(iso_tp_frames("7E9", payload)) + "\r>"
    assert metric_value("atfTemp", raw, "7E1") is None

    data[13] = 0x4E
    payload = bytes.fromhex("62 01 A0") + bytes(data)
    raw = "\r".join(iso_tp_frames("7E9", payload)) + "\r>"
    approx(metric_value("atfTemp", raw, "7E1"), 38.0, 1e-9)


@test
def t_header_filtering_and_multi_ecu():
    # 7E8 응답은 7E4 물리 요청의 응답이 아니다
    assert not matches_header("7E4", 0x7E8)
    assert matches_header("7E4", 0x7EC)
    assert matches_header("7DF", 0x7E8)
    assert matches_header("7DF", 0x7EC)   # 7E8~7EF 모두 기능 요청 응답 범위
    assert not matches_header("7DF", 0x7E0)
    assert matches_header(None, 0x123456)

    # 기능 브로드캐스트 01 0C: 7E8, 7E9 둘 다 응답 → 7E8 값을 사용
    raw = "7E8 04 41 0C 1A F8\r7E9 04 41 0C 0F A0\r\r>"
    approx(metric_value("engineRpm", raw, "7DF"), 1726.0)


@test
def t_no_header_mode_and_padding():
    msgs = parse("41 0C 1A F8\r\n>", "7DF")
    assert len(msgs) == 1 and msgs[0][0] is None
    approx(metric_value("engineRpm", "41 0C 1A F8\r>", "7DF"), 1726.0)

    # 단일 프레임 패딩(AA)은 PCI 길이만큼만 자른다
    msgs = parse("7E8 03 41 05 7B AA AA AA AA AA", "7DF")
    assert msgs[0][1] == bytes.fromhex("41 05 7B")

    # 공백 없이 붙은 프레임
    msgs = parse("7E804410C1AF8", "7DF")
    assert len(msgs) == 1 and msgs[0][0] == 0x7E8 and msgs[0][1] == bytes.fromhex("41 0C 1A F8")


@test
def t_non_data_and_negative_response():
    assert parse("SEARCHING...\rNO DATA\r\r>", "7E4") == []
    msgs = parse("7EC 03 7F 22 11\r>", "7E4")
    assert msgs[0][1] == bytes.fromhex("7F 22 11")
    assert metric_value("packCurrent", "7EC 03 7F 22 11\r>", "7E4") is None
    # 실차 스캔의 미지원 응답(7F 22 12, 7F 21 11)도 값이 나오면 안 된다
    assert metric_value("motorTemp", "7EB 03 7F 22 12\r>", "7E3") is None
    assert metric_value("atfTemp", "7E9 03 7F 21 11\r>", "7E1") is None


@test
def t_bounds_check_never_crash():
    # 짧은 응답들로 모든 소스를 디코딩해도 예외 없이 None 이어야 한다
    for mid, m in METRICS.items():
        for src in m["sources"]:
            if src.get("type") != "obd":
                continue
            for payload in (b"", b"\x41", bytes.fromhex("61 01 00"), bytes.fromhex("62 01 01 FF"),
                            bytes.fromhex("41 0C"), bytes.fromhex("62 E0 02 AA")):
                try:
                    decode_payload(src, payload)
                except Exception as e:  # noqa: BLE001
                    raise AssertionError(f"{mid} 소스 디코딩 중 예외: {e}")


@test
def t_config_sanity():
    assert CFG["fuelTankLiters"] == 65
    ids = [m["id"] for m in CFG["metrics"]]
    expected = ["batteryVoltage", "packCurrent", "packVoltage", "socPct", "availChargeKw", "availDischargeKw", "coolantTemp", "motorTemp", "atfTemp",
                "fuelPercent", "gpsAltitude", "gearSelector", "gearNumber", "motorRpm", "engineRpm", "engineLoad"]
    assert ids == expected, ids
    assert len(CFG["diagnostics"]) >= 26
    diag = CFG["diagnostics"]
    for must in ("AT I", "AT RV", "7DF|01 00", "7E4|21 01", "7E4|22 01 01", "7E4|01 9A", "7E1|22 01 A4"):
        assert must in diag, must
    for h in ("7E0", "7E1", "7E2", "7E3", "7E4"):
        for cmd in ("21 01", "22 01 01", "01 9A", "22 01 A4"):
            assert f"{h}|{cmd}" in diag, f"{h}|{cmd}"
    valid_dec = {"u8", "s8", "u16be", "s16be", "u16le", "s16le", "u32be", "s32be", "f32be", "f32le"}
    for m in CFG["metrics"]:
        assert m["sources"], m["id"]
        for s in m["sources"]:
            if s.get("type") == "obd":
                assert s["decoder"] in valid_dec, s
                assert s["offset"] >= 0

    # v1.1 실차 보정값 고정 (회귀 방지)
    pc = METRICS["packCurrent"]["sources"][0]
    assert (pc["header"], pc["cmd"], pc["offset"], pc["decoder"], pc["scale"]) == ("7E4", "21 01", 10, "s16be", 0.1)
    pc2 = METRICS["packCurrent"]["sources"][1]
    assert (pc2["header"], pc2["cmd"], pc2["offset"], pc2["decoder"], pc2["scale"]) == ("7E4", "01 9A", 4, "s16be", 0.1)
    pv = METRICS["packVoltage"]["sources"][0]
    assert (pv["header"], pv["cmd"], pv["offset"], pv["decoder"], pv["scale"]) == ("7E4", "21 01", 12, "u16be", 0.1)
    pv2 = METRICS["packVoltage"]["sources"][1]
    assert (pv2["header"], pv2["cmd"], pv2["offset"], pv2["decoder"], pv2["scale"]) == ("7E4", "01 9A", 2, "u16be", 0.015625)
    mt = METRICS["motorTemp"]["sources"][0]
    assert (mt["header"], mt["cmd"], mt["offset"], mt["decoder"], mt["scale"], mt["bias"]) == ("7E3", "21 02", 12, "u8", 2.0, 0.0)
    assert (mt["min"], mt["max"]) == (-40, 200)
    mf = METRICS["motorTemp"]["sources"][1]
    assert (mf["header"], mf["cmd"], mf["offset"], mf["decoder"], mf["bias"]) == ("7E3", "21 01", 8, "u8", -40)
    soc = METRICS["socPct"]["sources"][0]
    assert (soc["header"], soc["cmd"], soc["offset"], soc["decoder"], soc["scale"]) == ("7E4", "21 01", 4, "u8", 0.5)
    at = METRICS["atfTemp"]["sources"][0]
    assert (at["header"], at["cmd"], at["offset"], at["decoder"], at["bias"]) == ("7E1", "22 01 A0", 13, "u8", -40)
    assert at.get("nullWhenZero") is True
    # v1.3 실차 보정값 고정 (회귀 방지)
    mr = METRICS["motorRpm"]["sources"][0]
    assert (mr["header"], mr["cmd"], mr["offset"], mr["decoder"]) == ("7E1", "22 01 A0", 28, "u16be")
    assert float(mr.get("scale", 1.0)) == 0.25
    gs = METRICS["gearSelector"]["sources"][0]
    gn = METRICS["gearNumber"]["sources"][0]
    assert (gs["header"], gs["cmd"], gs["offset"], gs["decoder"]) == ("7E1", "22 01 A0", 20, "u8")
    assert (gn["header"], gn["cmd"], gn["offset"], gn["decoder"]) == ("7E1", "22 01 A0", 21, "u8")


def main():
    failed = 0
    for fn in TESTS:
        try:
            fn()
            print(f"PASS  {fn.__name__}")
        except Exception as e:  # noqa: BLE001
            failed += 1
            print(f"FAIL  {fn.__name__}: {e}")
    print(f"\n{len(TESTS) - failed}/{len(TESTS)} passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
