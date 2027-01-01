#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
宝骏云朵 StarRange 实车验收脚本（无需修改系统，只读校验）

用法：
    python verify_yunduo.py
    python verify_yunduo.py --host TARGET_HOST --port 5557
    python verify_yunduo.py --apk <本地APK路径> --out <报告路径>

检查项：
  1. 无线 ADB 连通与 boot_completed
  2. /system/priv-app/StarRange/StarRange.apk 部署存在且与本地 APK 一致
  3. privapp 白名单权限 CAR_VENDOR_EXTENSION / CAR_MILEAGE 已授予
  4. RangeService 采样有效（SOC / ODO / remaining）
  5. 近 30 秒无 AndroidRuntime FATAL EXCEPTION
"""
import argparse
import hashlib
import os
import re
import subprocess
import sys
import time

WORK = os.path.dirname(os.path.abspath(__file__))
_SDK_ADB = "C:/Android/Sdk/platform-tools/adb.exe"
ADB = os.environ.get("ADB") or (_SDK_ADB if os.path.exists(_SDK_ADB) else "adb")
PKG = "com.sgmwstarlight.starrange"
PRIV_APK = "/system/priv-app/StarRange/StarRange.apk"
WHITELIST = "/system/etc/permissions/privapp-permissions-platform.xml"
REQUIRED_PERMS = (
    "android.car.permission.CAR_VENDOR_EXTENSION",
    "android.car.permission.CAR_MILEAGE",
    "android.car.permission.CAR_INFO",
    "android.car.permission.CAR_SPEED",
    "android.car.permission.CAR_ENERGY",
)


def default_apk():
    """Local APK to compare against the deployed copy (env STARRANGE_APK wins)."""
    env = os.environ.get("STARRANGE_APK")
    if env:
        return env
    for rel in (("..", "..", "prebuilt"), ("..", "..", "dist")):
        d = os.path.abspath(os.path.join(WORK, *rel))
        if os.path.isdir(d):
            hits = sorted(f for f in os.listdir(d) if f.endswith(".apk"))
            if hits:
                return os.path.join(d, hits[0])
    return os.path.join(WORK, "StarRange-android9.apk")


def run(*args):
    try:
        p = subprocess.run([ADB, *args], capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=40)
    except subprocess.TimeoutExpired:
        return "TIMEOUT"
    return (p.stdout + p.stderr).strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default=os.environ.get("ADB_HOST", ""))
    ap.add_argument("--port", default=os.environ.get("ADB_PORT", "5557"))
    ap.add_argument("--apk", default=default_apk())
    ap.add_argument("--out", default=os.path.join(WORK, "verify_result.txt"))
    a = ap.parse_args()
    if not a.host:
        ap.error("missing --host <车机IP> (or ADB_HOST)")

    target = f"{a.host}:{a.port}" if a.port else a.host
    lines = []
    def out(s=""):
        print(s)
        lines.append(s)

    out("===== 宝骏云朵 StarRange 实车验收 =====")
    out(f"target: {target}")

    conn = run("connect", target)
    out(f"adb connect: {conn}")

    results = {}
    def check(name, ok, detail=""):
        results[name] = bool(ok)
        out(f"[{'PASS' if ok else 'FAIL'}] {name:<38} {detail}")

    state = run("-s", target, "get-state")
    boot = run("-s", target, "shell", "getprop", "sys.boot_completed")
    check("ADB 连通", state == "device" and boot == "1", f"state={state} boot={boot}")

    local_sha = ""
    if os.path.isfile(a.apk):
        local_sha = hashlib.sha256(open(a.apk, "rb").read()).hexdigest()
    remote_sha = run("-s", target, "shell", "sha256sum", PRIV_APK).split()[0] if state == "device" else ""
    check("priv-app 部署与哈希一致", bool(local_sha) and remote_sha == local_sha,
          f"local={local_sha[:16]} remote={remote_sha[:16]}")

    wl = ""
    for wl_path in (WHITELIST, "/system/etc/permissions/privapp-permissions-starrange.xml"):
        text = run("-s", target, "shell", "cat", wl_path)
        if PKG in text and "CAR_VENDOR_EXTENSION" in text:
            wl = text
            break
    check("权限白名单已写入", bool(wl), f"size={len(wl)}")

    pkg_dump = ""
    for _ in range(3):
        pkg_dump = run("-s", target, "shell", "dumpsys", "package", PKG)
        if "versionName" in pkg_dump:
            break
    granted = {p: f"{p}: granted=true" in pkg_dump for p in REQUIRED_PERMS}
    for p in REQUIRED_PERMS:
        check(p.split(".")[-1], granted[p])

    svc = ""
    for _ in range(3):
        svc = run("-s", target, "shell", "dumpsys", "activity", "service", f"{PKG}/.RangeService")
        if "soc=" in svc:
            break
    m = re.search(r"soc=([\d.]+).*?odo=([\d.]+).*?remaining=([\d.]+)", svc)
    check("RangeService 续航采样有效", bool(m),
          f"soc={m.group(1)} odo={m.group(2)} remaining={m.group(3)}" if m else "no valid sample")

    log = run("-s", target, "logcat", "-d", "-s", "StarRange:V AndroidRuntime:E")
    m20 = re.search(r"EnergyCenter recent20=([\d.]+) kWh/100km", log)
    check("近 20 km 平均能耗已读取", bool(m20), f"{m20.group(1)} kWh/100km" if m20 else "EnergyCenter unavailable")

    mwin = re.search(r"windowKm=([\d.]+) avg=([\d.]+)", svc)
    if mwin and m20:
        win_km, win_avg = map(float, mwin.groups())
        r20 = float(m20.group(1))
        ok = 3 <= win_avg <= 30 and abs(win_avg - r20) < 0.3 * r20
        check("近期电耗按最近 50 km OEM 口径校准", ok,
              f"window={win_km:.1f}km avg={win_avg:.2f} recent20={r20:.2f}")
    else:
        check("近期电耗按最近 50 km OEM 口径校准", False, "window avg or recent20 missing")

    mrate = re.search(r"usable=([\d.]+|NaN).*?energyKm=([\d.]+|NaN) rate=([\d.]+)", svc)
    blended = None
    if mrate:
        usable_s, energy_s, rate_s = mrate.groups()
        blended = float(rate_s)
        if usable_s != "NaN" and energy_s != "NaN":
            usable, energy_km = float(usable_s), float(energy_s)
            ok = 3 <= blended <= 100 and abs(energy_km - 100 * usable / blended) < 1.0
            check("预估续航按融合电耗估算", ok,
                  f"usable={usable:.2f} rate={blended:.2f} energyKm={energy_km:.2f}")
        else:
            # 上游校验会拒绝与 SOC 偏差 >25% 的 BMS 可用电量（云朵低 SOC 时
            # ratedKwh 跟着剩余电量走），此时续航按 SOC 兜底，只校验融合电耗有效。
            mr = re.search(r"remaining=([\d.]+)", svc)
            ok = 3 <= blended <= 100 and bool(mr) and float(mr.group(1)) > 0
            check("预估续航按融合电耗估算", ok,
                  f"rate={blended:.2f} remaining={mr.group(1) if mr else '?'} (SOC 兜底)")
    else:
        check("预估续航按融合电耗估算", False, "rate missing")

    mg = re.search(r"gear=(-?\d+).*?power=([\d.-]+)kW", svc)
    check("云朵挡位映射与驻车功率有效",
          bool(mg) and int(mg.group(1)) in (10, 12, 14) and float(mg.group(2)) > 0,
          f"gear={mg.group(1)} power={mg.group(2)}kW" if mg else "gear/power missing")

    ma = re.search(r"auxKw=([\d.-]+)", svc)
    check("空调与设备估算已学习", bool(ma) and float(ma.group(1)) > 0,
          f"auxKw={ma.group(1)}" if ma else "auxKw missing")

    mo = re.search(r"out=([\d.]+) in=0\.00", svc)
    check("OEM 累计电量计数器已接入", bool(mo) and float(mo.group(1)) > 1,
          f"cumulative={mo.group(1)} kWh" if mo else "energy-center counter missing")

    ms = re.search(r"\| since km=([\d.]+) measured=([\d.]+) kWh=([\d.]+)", svc)
    if ms and blended:
        km, measured, kwh = map(float, ms.groups())
        trip_rate = 100 * kwh / measured if measured > 0.3 else 0
        range_used = 100 * kwh / blended
        ok = 3 <= trip_rate <= 30 and abs(trip_rate - blended) < 0.5 * blended \
             and abs(range_used - km) < 0.5 * max(km, 0.1)
        check("行程能耗与消耗续航口径自洽", ok,
              f"since={km:.2f}km kWh={kwh:.3f} rate={trip_rate:.2f} used={range_used:.2f}km rate={blended:.2f}")
    else:
        check("行程能耗与消耗续航口径自洽", False, "since statistics or rate missing")

    mm = re.search(r"monthKm=([\d.]+) monthKWh=([\d.]+|NaN)", svc)
    if mm and mm.group(2) != "NaN" and m20:
        km, kwh = float(mm.group(1)), float(mm.group(2))
        r20 = float(m20.group(1))
        rate = 100 * kwh / km if km > 0.1 else 0
        ok = 3 <= rate <= 30 and abs(rate - r20) < 0.5 * r20
        check("本月消耗电量与里程口径自洽", ok,
              f"month={km:.2f}km kWh={kwh:.3f} rate={rate:.2f} recent20={r20:.2f}")
    else:
        check("本月消耗电量与里程口径自洽", False, "month counters missing")

    ha = re.search(r"historyKm=([\d.]+) historyAvg=([\d.]+|NaN)", svc)
    if ha and ha.group(2) != "NaN" and m20:
        km, rate = float(ha.group(1)), float(ha.group(2))
        r20 = float(m20.group(1))
        ok = km >= 10 and 3 <= rate <= 30 and abs(rate - r20) < 0.5 * r20
        check("长期平均电耗与 OEM 口径自洽", ok,
              f"history={km:.2f}km avg={rate:.2f} recent20={r20:.2f}")
    else:
        check("长期平均电耗与 OEM 口径自洽", False, "history average missing")

    vhal = run("-s", target, "shell", "dumpsys", "activity", "service", f"{PKG}/.RangeService", "vhal")
    check("HVAC_CURRENT_POWER 可读", "HVAC_CURRENT_POWER=[" in vhal,
          next((l.strip() for l in vhal.splitlines() if "HVAC_CURRENT_POWER" in l), "unavailable"))

    # Bring the window to the summary page first: the energy chart animates, and
    # uiautomator refuses to dump while any view keeps invalidating.
    run("-s", target, "shell", "am start -n", f"{PKG}/.MainActivity",
        "-a", "com.sgmwstarlight.starrange.SHOW_MILEAGE", "> /dev/null 2>&1")
    time.sleep(2)
    ui, mt = "", None
    for _ in range(4):
        ui = run("-s", target, "shell",
                 "rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; "
                 "cat /data/local/tmp/ui.xml 2>/dev/null")
        mt = re.search(r'text="行程与能耗"[^>]*bounds="\[\d+,(\d+)\]', ui)
        if mt:
            break
        time.sleep(1)
    check("顶部状态栏无遮挡", bool(mt) and int(mt.group(1)) >= 102,
          f"title_y={mt.group(1)}" if mt else "title not found")

    crash = log
    fatal = [l for l in crash.splitlines() if "Process: com.sgmwstarlight.starrange" in l]
    check("无闪退 FATAL EXCEPTION", not fatal, f"count={len(fatal)}")

    ok = all(results.values())
    out("")
    out("VERDICT: " + ("CAR_DATA_OK" if ok else "CHECK_FAILED"))
    with open(a.out, "w", encoding="utf-8") as fp:
        fp.write("\n".join(lines) + "\n")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
