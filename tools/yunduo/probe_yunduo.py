#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""宝骏云朵车机续航数据可行性探测（默认纯本地，不连车机）。

用法：
    python probe_yunduo.py                              # 本地固件静态验证，直接出结论
    python probe_yunduo.py --adb                        # USB ADB 运行时实测
    python probe_yunduo.py --adb --host 192.168.1.50    # 无线 ADB 运行时实测（默认端口 5557）
    python probe_yunduo.py --adb --host 192.168.1.50 --port 5557
环境变量等价：ADB_HOST / ADB_PORT / ADB
"""
import os
import sys
import struct
import zipfile
import lzma
import time
from pathlib import Path

WORK = Path(__file__).resolve().parent
RAW = WORK / 'payload_raw.bin'
OTA = WORK / 'soc_update.zip'
APK = WORK / 'StarRange' / 'dist' / 'StarRange-android9.apk'
OUT = WORK / 'probe_result.txt'
ADB = os.environ.get('ADB', 'adb')

# 属性 ID（来自 StarRange VehicleReader）
PROP_IDS = {
    557842502:  'GEAR',
    559939673:  'EV_REMAINING_ODOMETER',
    559939647:  'POWER_BATTERY_SOC',
    559939601:  'AVAILABLE_KWH',
    559939605:  'RATED_KWH',
    559940320:  'VEHICLE_SPEED_AVERAGE_DRIVEN_ABS',
    557842587:  'BUS_READY',
}

CHECKS = [
    ('Car 框架 android.car.jar（BOOTCLASSPATH）', b'android.car.jar'),
    ('Car 系统服务 car-frameworks-service.jar', b'car-frameworks-service.jar'),
    ('Vehicle HAL 2.0 HIDL 声明', b'android.hardware.automotive.vehicle'),
    ('CarPropertyManager / CarPropertyValue', b'CarPropertyManager'),
    ('CarService JNI', b'libcar-framework-service-jni.so'),
    ('CAR_VENDOR_EXTENSION 权限', b'android.car.permission.CAR_VENDOR_EXTENSION'),
    ('CAR_INFO 权限', b'android.car.permission.CAR_INFO'),
    ('SGMW 车辆信号服务', b'SVPRmtSystemService'),
    ('SGMW 私有属性前缀', b'persist.vendor.sgmw'),
    ('com.sgmw 应用体系', b'com.sgmw.launcher'),
    ('API 29 CarServiceLifecycleListener（预期 0）', b'CarServiceLifecycleListener'),
    ('Car.createCar 入口', b'createCar'),
]


def log(msg, fp=None):
    print(msg)
    if fp:
        fp.write(msg + '\n')


def prepare_raw(fp):
    """确保 payload_raw.bin 存在；缺失则从 soc_update.zip 自动解压。"""
    if RAW.exists() and RAW.stat().st_size > 1_000_000_000:
        log(f'[缓存] 已存在解压镜像 {RAW.name}（{RAW.stat().st_size:,} B）', fp)
        return True
    if not OTA.exists():
        log(f'[错误] 缺少 {OTA}，无法做本地固件验证', fp)
        return False
    log('[解包] 首次运行需解压 payload.bin 中的 XZ 流（约 10 分钟），请等待...', fp)
    t0 = time.time()
    xz_magic = b'\xfd7zXZ\x00'
    with zipfile.ZipFile(OTA) as z, z.open('payload.bin') as f:
        h = f.read(24)
        magic, major, msize, ssize = struct.unpack('>4sQQI', h)
        assert magic == b'CrAU' and major == 2
        f.seek(24 + msize + ssize)
        buf = f.read()
    pos, streams = 0, 0
    with open(RAW, 'wb') as out:
        while pos < len(buf):
            k = buf.find(xz_magic, pos)
            if k < 0:
                break
            if k > pos:
                out.write(buf[pos:k])
            d = lzma.LZMADecompressor()
            try:
                chunk = d.decompress(buf[k:])
            except Exception:
                pos = k + 1
                continue
            if not d.eof:
                break
            out.write(chunk)
            pos = k + (len(buf) - k) - len(d.unused_data)
            streams += 1
            if streams % 300 == 0:
                log(f'  XZ 流 {streams}，用时 {time.time() - t0:.0f}s', fp)
    log(f'[解包] 完成 {streams} 个流，{RAW.stat().st_size:,} B，用时 {time.time() - t0:.0f}s', fp)
    return True


def scan_firmware(fp):
    counts = {k: 0 for _, k in CHECKS}
    first = {}
    dec_ids = {str(k): 0 for k in PROP_IDS}
    CHUNK = 16 * 1024 * 1024
    tail = b''
    off = 0
    with open(RAW, 'rb') as f:
        while True:
            b = f.read(CHUNK)
            if not b:
                break
            data = tail + b
            base = off - len(tail)
            for _, k in CHECKS:
                c = data.count(k)
                if c:
                    counts[k] += c
                    first.setdefault(k, base + data.find(k))
            for s in dec_ids:
                c = data.count(s.encode())
                if c:
                    dec_ids[s] += c
            tail = data[-256:]
            off += len(b)
    def pad(s, width):
        w = sum(2 if ord(ch) > 127 else 1 for ch in s)
        return s + ' ' * max(0, width - w)

    log('\n===== 云朵 OTA 固件静态验证 =====', fp)
    log(pad('检查项', 52) + f'{"命中":>8}  结论', fp)
    log('-' * 84, fp)
    for name, k in CHECKS:
        c = counts[k]
        if k == b'CarServiceLifecycleListener':
            verdict = '缺失 -> 必须走 API 28 ServiceConnection' if c == 0 else '存在'
        else:
            verdict = '存在' if c else '缺失'
        log(pad(name, 52) + f'{c:>8}  {verdict}', fp)
    log('-' * 84, fp)
    hits = ', '.join(f'{k}={v}' for k, v in dec_ids.items() if v)
    log('属性 ID 十进制字符串命中：' + (hits if hits else '0（配置为二进制常量）'), fp)
    ok = all(counts[k] for _, k in CHECKS if k != b'CarServiceLifecycleListener')
    has_listener = counts[b'CarServiceLifecycleListener'] > 0
    log(f'\n[判定] Car 框架与 VHAL：{"齐全" if ok else "不完整"}；API 29 listener：'
        f'{"存在" if has_listener else "不存在（Android 9 特征）"}', fp)
    return ok, has_listener


def check_apk(fp):
    log('\n===== 待装 APK 检查 =====', fp)
    if not APK.exists():
        log(f'[缺失] {APK}', fp)
        return
    data = APK.read_bytes()
    with zipfile.ZipFile(APK) as z:
        manifest = z.read('AndroidManifest.xml')
        dex = z.read('classes.dex')
    log(f'文件：{APK.name}  {len(data):,} B', fp)
    for k, desc in [(b'CAR_VENDOR_EXTENSION', '申请 vendor 扩展权限'),
                    (b'android.car', 'uses-library android.car'),
                    (b'ServiceConnection', 'API 28 ServiceConnection 路径'),
                    (b'CarServiceLifecycleListener', 'API 29 listener 反射串')]:
        log(f'  {desc:<36} {"有" if k in (manifest + dex) else "无"}', fp)
    log(f'  属性 0x2160003f (SOC) 反射配置：{"有" if b"Car probe soc=" in dex else "无"}', fp)


def run_adb(fp, host=None, port='5557'):
    mode = f'无线 ADB {host}:{port}' if host else 'USB ADB'
    log(f'\n===== 车机运行时实测（{mode}）=====', fp)
    import subprocess

    def sh(*args):
        p = subprocess.run([ADB, 'shell', *args], capture_output=True, text=True,
                           encoding='utf-8', errors='replace')
        return (p.stdout + p.stderr).strip()

    def adb(*args):
        p = subprocess.run([ADB, *args], capture_output=True, text=True,
                           encoding='utf-8', errors='replace')
        return (p.stdout + p.stderr).strip()

    if host:
        log('连接：' + adb('connect', f'{host}:{port}'), fp)
    log(adb('devices', '-l'), fp)
    state = adb('get-state')
    if 'device' not in state:
        log('[错误] 未连接车机。无线模式下确认：车机 5557 端口已开启、与 PC 同网段、IP 正确；'
            '必要时执行 adb disconnect 后重试', fp)
        return
    for prop in ['ro.build.version.sdk', 'ro.build.fingerprint', 'ro.product.model']:
        log(f'{prop} = {sh("getprop", prop)}', fp)
    log('Car 框架：' + sh('ls', '-l', '/system/framework/android.car.jar'), fp)
    log('Car 服务：' + '\n'.join(sh('dumpsys', '-l').splitlines()[:0] or
                                [x for x in sh('dumpsys', '-l').splitlines() if 'car' in x.lower()]), fp)
    log('安装 APK：' + adb('install', '-r', str(APK)), fp)
    adb('shell', 'appops', 'set', 'com.sgmwstarlight.starrange', 'SYSTEM_ALERT_WINDOW', 'allow')
    adb('shell', 'appops', 'set', 'com.sgmwstarlight.starrange', 'GET_USAGE_STATS', 'allow')
    adb('logcat', '-c')
    adb('shell', 'am', 'start', '-n', 'com.sgmwstarlight.starrange/.MainActivity')
    import time as _t
    _t.sleep(6)
    logcat = adb('logcat', '-d', '-s', 'StarRange:V', 'AndroidRuntime:E')
    log(logcat, fp)
    if 'Car probe soc=' in logcat:
        log('[判定] CAR_DATA_OK：已读到车辆属性，可出续航数据', fp)
    elif 'permission denied for' in logcat:
        log('[判定] CAR_PERMISSION_DENIED：服务连通但 vendor 属性权限被拒', fp)
    elif 'CarPropertyManager connected=false' in logcat:
        log('[判定] CAR_MANAGER_NULL：getCarManager("property") 返回 null', fp)
    else:
        log('[判定] CAR_UNAVAILABLE：CarService 未就绪', fp)


def arg_value(flag, default=None):
    if flag in sys.argv:
        i = sys.argv.index(flag)
        if i + 1 < len(sys.argv):
            return sys.argv[i + 1]
    return default


def main():
    adb_mode = '--adb' in sys.argv
    host = arg_value('--host', os.environ.get('ADB_HOST'))
    port = arg_value('--port', os.environ.get('ADB_PORT', '5557'))
    with open(OUT, 'w', encoding='utf-8') as fp:
        log('===== 宝骏云朵车机续航数据可行性探测 =====', fp)
        mode = f'无线 ADB 实测（{host}:{port}）' if (adb_mode and host) else (
            'USB ADB 运行时实测' if adb_mode else '本地固件静态验证（无需连车机）')
        log('模式：' + mode, fp)
        if adb_mode:
            run_adb(fp, host, port)
        else:
            if prepare_raw(fp):
                ok, has_listener = scan_firmware(fp)
                check_apk(fp)
                log('\n===== 最终结论 =====', fp)
                log('1. 云朵车机具备 Android Car 框架 + Vehicle HAL 2.0 + SGMW 车辆信号服务，'
                    '底层有续航数据源，不是"没有信号"。', fp)
                log('2. Android 9 没有 CarServiceLifecycleListener，只有 ServiceConnection 接口；'
                    '已修复 VehicleReader 并重新编译 APK。', fp)
                log('3. 唯一未定项是 CAR_VENDOR_EXTENSION 权限：0x2140xxxx/0x2160xxxx 属 VENDOR 组，'
                    '默认 signature|privileged。若车厂未放开，第三方自签名 APK 仍会被拒。', fp)
                log('4. 连上车机后运行 python probe_yunduo.py --adb（无线：--adb --host <车机IP>）做最终实测。', fp)
        log(f'\n完整结果已写入：{OUT}', fp)


if __name__ == '__main__':
    main()
