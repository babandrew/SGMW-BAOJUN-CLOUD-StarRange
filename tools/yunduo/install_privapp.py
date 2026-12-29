#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Deploy StarRange as a system priv-app on Baojun Yunduo (Android 9, adb root).

The whitelist XML must be the FULL file pulled from the head unit (see
merge_whitelist.py); pushing the snippet alone would strip other apps.

Usage:
    python install_privapp.py                 # update APK only (no reboot)
    python install_privapp.py --whitelist     # also push privapp-permissions XML + reboot
    python install_privapp.py --host 192.168.1.50 --port 5557

The head unit mounts / read-only after boot, so every run remounts rw first.
"""
import os
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.abspath(__file__))
APK = os.environ.get("STARRANGE_APK", os.path.join(ROOT, "..", "..", "dist", "StarRange-android9.apk"))
XML = os.environ.get("PRIVAPP_XML", os.path.join(ROOT, "privapp-permissions-platform.xml"))
_SDK_ADB = "C:/Android/Sdk/platform-tools/adb.exe"
ADB = os.environ.get("ADB") or (_SDK_ADB if os.path.exists(_SDK_ADB) else "adb")
PKG = "com.sgmwstarlight.starrange"


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


HOST = arg("--host", os.environ.get("ADB_HOST", ""))
if not HOST:
    sys.exit("missing --host <车机IP> (or ADB_HOST)")
PORT = arg("--port", "5557")
TARGET = f"{HOST}:{PORT}"
WHITELIST = "--whitelist" in sys.argv


def adb(*args, check=True):
    p = subprocess.run([ADB, "-s", TARGET, *args], capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    out = (p.stdout + p.stderr).strip()
    if check and p.returncode != 0:
        print("FAIL", " ".join(args[:3]), out[:400])
        sys.exit(1)
    return out


def main():
    subprocess.run([ADB, "connect", TARGET], capture_output=True)
    print("device:", adb("shell", "getprop ro.build.fingerprint"))
    print("remount:", adb("shell", "mount -o remount,rw /") or "rw")
    print("push apk:", adb("push", APK, "/system/priv-app/StarRange/StarRange.apk").splitlines()[-1])
    if WHITELIST:
        print("push xml:", adb("push", XML, "/system/etc/permissions/privapp-permissions-platform.xml").splitlines()[-1])
    adb("shell", "chmod 755 /system/priv-app/StarRange")
    adb("shell", "chmod 644 /system/priv-app/StarRange/StarRange.apk /system/etc/permissions/privapp-permissions-platform.xml")
    if WHITELIST:
        print("rebooting to reload privapp-permissions...")
        adb("reboot", check=False)
        t = time.time()
        while time.time() - t < 180:
            subprocess.run([ADB, "connect", TARGET], capture_output=True)
            if adb("shell", "getprop sys.boot_completed", check=False).strip() == "1":
                break
            time.sleep(5)
        else:
            print("TIMEOUT waiting for boot")
            sys.exit(1)
    # Allow StarRange to read the OEM energy-center 20 km average (its app is
    # not signed with the SGMW platform key, so the Room DB needs DAC read access).
    adb("shell", "chmod 755 /data/data/com.sgmw.lingos.setting "
                 "/data/data/com.sgmw.lingos.setting/databases", check=False)
    adb("shell", "chmod 644 /data/data/com.sgmw.lingos.setting/databases/energycenter*", check=False)
    adb("shell", f"pm grant {PKG} android.car.permission.CAR_SPEED", check=False)
    adb("shell", f"pm grant {PKG} android.car.permission.CAR_ENERGY", check=False)
    adb("shell", f"appops set {PKG} SYSTEM_ALERT_WINDOW allow", check=False)
    adb("shell", f"appops set {PKG} GET_USAGE_STATS allow", check=False)
    adb("logcat", "-c", check=False)
    adb("shell", f"am force-stop {PKG}")
    adb("shell", "am start -n com.sgmwstarlight.starrange/.MainActivity")
    adb("shell", "sleep 8")
    print("=== grants ===")
    for line in adb("shell", f"dumpsys package {PKG}").splitlines():
        if any(k in line for k in ("codePath", "CAR_VENDOR_EXTENSION:", "CAR_MILEAGE:")):
            print(" ", line.strip())
    print("=== probe ===")
    log = adb("logcat", "-d", "-s", "StarRange:V", "AndroidRuntime:E")
    for line in log.splitlines():
        if any(k in line for k in ("Car probe", "EnergyCenter", "permission denied", "FATAL EXCEPTION")):
            print(" ", line.strip())
    print("=== service ===")
    srv = adb("shell", f"dumpsys activity service {PKG}/.RangeService")
    for line in srv.splitlines():
        if "soc=" in line or "no valid sample" in line:
            print(" ", line.strip()[:360])


if __name__ == "__main__":
    main()
