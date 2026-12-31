#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Elm327Parser.kt / PidConfig.kt 의 로직을 파이썬으로 포팅한 단위 테스트.
- ISO-TP 멀티프레임 재조립 (7E4 21 01 = 62바이트 응답)
- 표준 OBD-II / 현대 HEV 확장 PID 디코딩 (assets/obd_pids.json 그대로 사용)
- 헤더 필터링, 무응답/오류 응답 처리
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
def t_multiframe_7E4_2101_current_voltage_motor_rpm():
    # 62바이트 payload: 61 01 + 60바이트
    data = bytearray(60)
    # overall byte 10-11 = data[8:10] = -1167 (-116.7 A)
    data[8:10] = (-1167 & 0xFFFF).to_bytes(2, "big")
    # overall byte 12-13 = data[10:12] = 2550 (255.0 V)
    data[10:12] = (2550).to_bytes(2, "big")
    # overall byte 53-54 = data[51:53] = -1500 rpm
    data[51:53] = (-1500 & 0xFFFF).to_bytes(2, "big")
    payload = bytes.fromhex("61 01") + bytes(data)
    assert len(payload) == 62
    raw = "\r".join(iso_tp_frames("7EC", payload)) + "\r\r>"
    assert raw.count("7EC") == 9  # 첫 프레임 1 + 연속 8 = 9프레임 (62바이트)
    msgs = parse(raw, "7E4")
    assert len(msgs) == 1
    assert msgs[0][0] == 0x7EC and len(msgs[0][1]) == 62
    approx(metric_value("packCurrent", raw, "7E4"), -116.7, 1e-6)
    approx(metric_value("packVoltage", raw, "7E4"), 255.0, 1e-6)
    approx(metric_value("motorRpm", raw, "7E4"), -1500.0, 1e-6)


@test
def t_multiframe_7E4_220101_offsets():
    data = bytearray(60)
    data[7:9] = (1732 & 0xFFFF).to_bytes(2, "big")      # 173.2 A
    data[9:11] = (2756).to_bytes(2, "big")             # 275.6 V
    data[50:52] = (-420 & 0xFFFF).to_bytes(2, "big")   # -420 rpm
    payload = bytes.fromhex("62 01 01") + bytes(data)
    raw = "\r".join(iso_tp_frames("7EC", payload)) + "\r>"
    approx(metric_value("packCurrent", raw, "7E4"), 173.2, 1e-6)
    approx(metric_value("packVoltage", raw, "7E4"), 275.6, 1e-6)
    approx(metric_value("motorRpm", raw, "7E4"), -420.0, 1e-6)


@test
def t_01_9A_sae_hybrid_voltage_current():
    payload = bytes.fromhex("41 9A") + (255 * 64).to_bytes(2, "big") + (250).to_bytes(2, "big")
    raw = "\r".join(iso_tp_frames("7EC", payload)) + "\r>"
    approx(metric_value("packVoltage", raw, "7E4"), 255.0, 1e-6)
    approx(metric_value("packCurrent", raw, "7E4"), 25.0, 1e-6)


@test
def t_7E3_22E002_motor_temp_and_rpm():
    data = bytearray(50)
    data[1:3] = (3000).to_bytes(2, "big")            # offset 1 (overall byte 4-5)
    data[9:11] = (6000).to_bytes(2, "big")           # 60.00 °C
    payload = bytes.fromhex("62 E0 02") + bytes(data)
    raw = "\r".join(iso_tp_frames("7EB", payload)) + "\r>"
    approx(metric_value("motorTemp", raw, "7E3"), 60.0, 1e-6)
    approx(metric_value("motorRpm", raw, "7E3"), 3000.0, 1e-6)


@test
def t_7E1_21A0_tcu_atf_gear_engine_rpm():
    data = bytearray(40)
    data[2:4] = (3212).to_bytes(2, "big")   # 803 rpm (offset 2)
    data[11] = 89                            # 49 °C (offset 11)
    data[19] = 4                             # gear number
    payload = bytes.fromhex("61 A0") + bytes(data)
    raw = "\r".join(iso_tp_frames("7E9", payload)) + "\r>"
    approx(metric_value("atfTemp", raw, "7E1"), 49.0, 1e-6)
    approx(metric_value("gearNumber", raw, "7E1"), 4.0, 1e-6)
    approx(metric_value("engineRpm", raw, "7E1"), 803.0, 1e-6)


@test
def t_7E1_2201A0_selector_gear_and_7E1_2201A4_nibble():
    data = bytearray(40)
    data[10] = 89   # offset 10 -> 49 °C
    data[17] = 8    # selector D
    data[18] = 4    # gear 4
    payload = bytes.fromhex("62 01 A0") + bytes(data)
    raw = "\r".join(iso_tp_frames("7E9", payload)) + "\r>"
    approx(metric_value("atfTemp", raw, "7E1"), 49.0, 1e-6)
    msgs = parse(raw, "7E1")
    sel = decode_payload(METRICS["gearSelector"]["sources"][0], msgs[0][1])
    assert sel == 8.0 and METRICS["gearSelector"]["sources"][0]["map"][str(int(sel))] == "D"
    gn = decode_payload(METRICS["gearNumber"]["sources"][0], msgs[0][1])
    approx(gn, 4.0)

    # 22 01 A4: offset 20, low nibble
    data2 = bytearray(40)
    data2[20] = 0x35  # low nibble = 5
    payload2 = bytes.fromhex("62 01 A4") + bytes(data2)
    raw2 = "\r".join(iso_tp_frames("7E9", payload2)) + "\r>"
    msgs2 = parse(raw2, "7E1")
    v = decode_payload(METRICS["gearNumber"]["sources"][2], msgs2[0][1])
    approx(v, 5.0)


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
    expected = ["batteryVoltage", "packCurrent", "packVoltage", "coolantTemp", "motorTemp", "atfTemp",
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
