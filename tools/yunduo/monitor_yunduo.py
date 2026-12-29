#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
宝骏云朵车机实时数据监测器（只读，不影响行车）

持续轮询 VHAL 全部属性 + StarRange 采样 + dsv_car_power + battery，
把变化项打印到控制台，并把全量快照写入 CSV / JSON。

用法：
    python monitor_yunduo.py                       # 每 2 秒采样，直到 Ctrl+C
    python monitor_yunduo.py --interval 1 --duration 300
    python monitor_yunduo.py --host 192.168.1.50 --port 5557
"""
import argparse
import csv
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime

WORK = os.path.dirname(os.path.abspath(__file__))
_SDK_ADB = "C:/Android/Sdk/platform-tools/adb.exe"
ADB = os.environ.get("ADB") or (_SDK_ADB if os.path.exists(_SDK_ADB) else "adb")
PKG = "com.sgmwstarlight.starrange"
NAMED = os.path.join(WORK, "yunduo_vhal_named.txt")
CSV_OUT = os.path.join(WORK, "yunduo_monitor.csv")
JSON_OUT = os.path.join(WORK, "yunduo_monitor_latest.json")
INVENTORY_OUT = os.path.join(WORK, "yunduo_available_data.json")

CFG_RE = re.compile(r"CarPropertyConfig\{mPropertyId=(\d+), mAccess=(\d+),.*?mType=class ([^}]+)\}")
EVENT_RE = re.compile(
    r"event count:(\d+), lastEvent:Property:(0x[0-9a-fA-F]+),timestamp:(\d+),"
    r"zone:(0x[0-9a-fA-F]+),floatValues: \[([^\]]*)\],int32Values: \[([^\]]*)\],"
    r"int64Values: \[([^\]]*)\],bytes: \[([^\]]*)\],string: (.*)"
)
KV_RE = re.compile(r"([A-Za-z_][\w.]*)=([^\s]+)")


def load_names():
    names = {}
    if not os.path.isfile(NAMED):
        return names
    for line in open(NAMED, encoding="utf-8", errors="replace"):
        m = re.match(r"\s*\d+\s+(0x[0-9a-f]+)\s+(\S+)\s+\d+\s+(\S+)", line)
        if m:
            names[int(m.group(1), 16)] = (m.group(2), m.group(3))
    return names


def sh(target, *args):
    try:
        p = subprocess.run([ADB, "-s", target, *args], capture_output=True,
                           text=True, encoding="utf-8", errors="replace",
                           timeout=15)
        return (p.stdout + p.stderr).strip()
    except Exception as e:
        return "ERROR: " + str(e)


def parse_vhal(dump, names):
    configs = {}
    for pid, acc, typ in CFG_RE.findall(dump):
        configs[int(pid)] = {"access": int(acc), "type": typ}
    events = {}
    for count, pid, ts, zone, fv, iv, i64, by, st in EVENT_RE.findall(dump):
        key = int(pid, 16)
        events[key] = {
            "count": int(count),
            "ts": ts,
            "zone": zone,
            "f": fv.strip(),
            "i": iv.strip(),
            "i64": i64.strip(),
            "b": by.strip(),
            "s": st.strip(),
        }
    props = {}
    for pid, cfg in configs.items():
        ev = events.get(pid, {})
        nm, typ = names.get(pid, ("<unnamed>", cfg["type"]))
        val = ev.get("f") or ev.get("i") or ev.get("i64") or ev.get("s") or ev.get("b")
        props[f"0x{pid:08x}"] = {
            "name": nm,
            "type": typ,
            "access": cfg["access"],
            "value": val,
            "float": ev.get("f", ""),
            "int": ev.get("i", ""),
            "count": ev.get("count", 0),
        }
    return props


def parse_kv(text, prefix_filter=None, require=None):
    out = {}
    for line in text.splitlines():
        if require and require not in line:
            continue
        for k, v in KV_RE.findall(line):
            if prefix_filter is None or k in prefix_filter:
                out[k] = v
    return out


def parse_plain(text, keys):
    out = {}
    for line in text.splitlines():
        m = re.match(r"^\s*([A-Za-z_]\w*):\s*(.+?)\s*$", line)
        if m and m.group(1) in keys:
            out[m.group(1)] = m.group(2)
    return out


CORE_KEYS = {
    "soc", "rawSoc", "odo", "gear", "charge", "power", "out", "in",
    "remaining", "full", "learned", "cycles", "dayKm", "sinceKm",
    "windowKm", "avg", "cltc", "available", "rated", "lastFull",
    "usable", "energyKm", "rate", "recent", "factory", "historyKm",
    "historyAvg", "month", "monthKm", "monthKWh", "plugged", "speed",
}
POWER_KEYS = {"Ignition", "Gear", "Voltage", "BCM", "KEY", "BacklightOn", "BtHfp", "BtPhone Calling"}
BATTERY_KEYS = {"AC powered", "USB powered", "Wireless powered", "status", "health",
                "level", "voltage", "temperature", "current now", "charge counter",
                "technology", "present"}


def snapshot(target, names):
    car = sh(target, "shell", "dumpsys", "car_service")
    svc = sh(target, "shell", "dumpsys", "activity", "service", f"{PKG}/.RangeService")
    pwr = sh(target, "shell", "dumpsys", "dsv_car_power")
    bat = sh(target, "shell", "dumpsys", "battery")
    log = sh(target, "logcat", "-d", "-s", "StarRange:V")
    recent = "—"
    m = re.findall(r"EnergyCenter recent20=([\d.]+) kWh/100km", log)
    if m:
        recent = m[-1]
    return {
        "vhal": parse_vhal(car, names),
        "starrange": parse_kv(svc, CORE_KEYS, require="sampleTime="),
        "power": parse_plain(pwr, POWER_KEYS),
        "battery": parse_plain(bat, BATTERY_KEYS),
        "recent20": recent,
    }


def flatten(snap):
    out = {}
    for pid, p in snap["vhal"].items():
        if p["value"]:
            out[f"VHAL:{pid}:{p['name']}"] = p["value"]
    for k, v in snap["starrange"].items():
        out[f"SR:{k}"] = v
    for k, v in snap["power"].items():
        out[f"PWR:{k}"] = v
    for k, v in snap["battery"].items():
        out[f"BAT:{k}"] = v
    out["SR:recent20"] = snap["recent20"]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default=os.environ.get("ADB_HOST", "192.168.1.50"))
    ap.add_argument("--port", default=os.environ.get("ADB_PORT", "5557"))
    ap.add_argument("--interval", type=float, default=2.0)
    ap.add_argument("--duration", type=float, default=0.0, help="0 = until Ctrl+C")
    ap.add_argument("--csv", default=CSV_OUT)
    ap.add_argument("--json", default=JSON_OUT)
    ap.add_argument("--inventory", default=INVENTORY_OUT)
    args = ap.parse_args()
    target = f"{args.host}:{args.port}" if args.port else args.host
    names = load_names()
    cp = subprocess.run([ADB, "connect", target], capture_output=True, text=True,
                        encoding="utf-8", errors="replace", timeout=15)
    conn = (cp.stdout + cp.stderr).strip()
    print(f"target={target} {conn}", flush=True)

    header = ["ts", "soc", "odo", "speed", "gear", "power", "available", "usable",
              "remaining", "energyKm", "rate", "recent", "cltc", "ignition",
              "battery_level", "battery_voltage", "battery_temp", "vhal_active"]
    fields = {}
    seen = {}
    changes = {}
    t0 = time.time()
    n = 0
    with open(args.csv, "w", newline="", encoding="utf-8-sig") as fp:
        w = csv.DictWriter(fp, fieldnames=header + ["vhal_json"])
        w.writeheader()
        try:
            while True:
                now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
                snap = snapshot(target, names)
                flat = flatten(snap)
                sr = snap["starrange"]
                pw = snap["power"]
                bat = snap["battery"]
                active = {pid: p for pid, p in snap["vhal"].items() if p["value"]}
                row = {
                    "ts": now,
                    "soc": sr.get("soc", ""),
                    "odo": sr.get("odo", ""),
                    "speed": sr.get("speed", ""),
                    "gear": pw.get("Gear", sr.get("gear", "")),
                    "power": sr.get("power", ""),
                    "available": sr.get("available", ""),
                    "usable": sr.get("usable", ""),
                    "remaining": sr.get("remaining", ""),
                    "energyKm": sr.get("energyKm", ""),
                    "rate": sr.get("rate", ""),
                    "recent": sr.get("recent", snap["recent20"]),
                    "cltc": sr.get("cltc", ""),
                    "ignition": pw.get("Ignition", ""),
                    "battery_level": bat.get("level", ""),
                    "battery_voltage": bat.get("voltage", ""),
                    "battery_temp": bat.get("temperature", ""),
                    "vhal_active": len(active),
                    "vhal_json": json.dumps({k: v["value"] for k, v in active.items()},
                                            ensure_ascii=False),
                }
                w.writerow(row)
                fp.flush()
                with open(args.json, "w", encoding="utf-8") as jf:
                    json.dump({"ts": now, "row": row, "vhal": active,
                               "starrange": sr, "power": pw, "battery": bat},
                              jf, ensure_ascii=False, indent=1)
                for k, v in flat.items():
                    seen[k] = v
                    if k not in fields or fields[k] != v:
                        delta = "" if k not in fields else f" (was {fields[k]})"
                        print(f"[{now}] {k} = {v}{delta}", flush=True)
                        fields[k] = v
                        changes[k] = changes.get(k, 0) + 1
                if n % 5 == 0 or n == 0:
                    inv = {}
                    for pid, p in snap["vhal"].items():
                        if p["value"]:
                            inv[pid] = {"name": p["name"], "type": p["type"],
                                        "access": p["access"], "value": p["value"],
                                        "event_count": p["count"]}
                    with open(args.inventory, "w", encoding="utf-8") as inf:
                        json.dump({"ts": now, "samples": n + 1,
                                   "active_vhal": len(inv),
                                   "vhal": inv, "changes": changes},
                                  inf, ensure_ascii=False, indent=1)
                n += 1
                if args.duration and time.time() - t0 >= args.duration:
                    break
                time.sleep(args.interval)
        except KeyboardInterrupt:
            pass
    print(f"DONE samples={n} active_vhal={len(seen)} csv={args.csv}", flush=True)


if __name__ == "__main__":
    sys.exit(main())
