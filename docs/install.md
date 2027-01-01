# 安装教程

[返回 README](../README.md)

本页给出三种把 YunduoRange 装到宝骏云朵车机上的完整步骤、卸载 / 回滚方法，以及每一步常见报错的处理。

> 全程 **P 挡、车辆静止、电量充足**。适配会 `remount /` 可写、写系统分区并重启车机一次，过程中**不要断电、不要熄火断电**。

## 0. 准备与前提检查

| 检查项 | 方法 | 期望结果 |
|---|---|---|
| 车机系统是 Android 9 | `adb -s <车机IP>:5557 shell getprop ro.build.version.release` | `9` |
| adbd 以 root 运行 | `adb -s <车机IP>:5557 shell id` | `uid=0(root)` |
| 车机已开无线 ADB | `adb connect <车机IP>:5557` | `connected to <车机IP>:5557` |
| 系统应用签名 / 权限方式可用 | `adb -s <车机IP>:5557 shell getprop ro.build.type` | `userdebug` |
| 应用已安装 | `adb -s <车机IP>:5557 shell dumpsys package com.sgmwstarlight.starrange \| grep versionName` | `versionName=1.0.2`（首次安装前为空） |

`<车机IP>` 是车机在你所在网络里的地址（车机热点或同一局域网）。端口固定 `5557`。

车机端如何开启无线 ADB：在车机「设置 → 系统 / 开发者选项」中打开 **无线 ADB 调试**（不同固件菜单名略有差异）。若车机没有该选项，只能先通过 USB ADB（如果有调试口）或 4S 渠道开启，再执行下面的步骤。

---

## 方式 A：单 APK 自举（推荐，无需电脑）

原理：`StarRange-android9.apk` 内置 `SelfInstall`。首次启动发现 `CAR_VENDOR_EXTENSION` 未授予（即还没适配）时，弹出「云朵车机适配」；点确认后，应用通过车机自带的调试服务 `127.0.0.1:5557`（root）执行 12 条固定命令完成自举，然后重启。

### 步骤

1. 把 [`prebuilt/YunduoRange-v1.0.2.apk`](../prebuilt/YunduoRange-v1.0.2.apk) 拷到 U 盘，插到车机上，用文件管理器点击安装；或 `adb -s <车机IP>:5557 install -r YunduoRange-v1.0.2.apk`（普通安装，先装到 `/data/app`）。
2. 打开桌面 **「里程记录」**。
3. 出现「云朵车机适配」弹窗 → 点 **一键完成适配**。
4. 等待「正在完成车机适配」→ 提示「适配完成，车机即将重启」→ 车机自动重启（约 1 分钟）。
5. 重启后打开「里程记录」，应直接看到两页数据；从「行程汇总」点「行程能耗」应显示曲线与分项。

### 它到底做了什么（12 条命令，源码 `SelfInstall.java`）

| # | 命令 | 作用 |
|---|---|---|
| 1 | `id` | 校验调试服务是 `uid=0(root)`，否则中止并提示 |
| 2 | `mount -o remount,rw /` | 系统分区挂为可写 |
| 3 | `mkdir -p /system/priv-app/StarRange` | 建 priv-app 目录 |
| 4 | `cp <自身 APK> /system/priv-app/StarRange/StarRange.apk` | 复制自身为系统应用 |
| 5 | `chmod 755 /system/priv-app/StarRange` | 目录权限 |
| 6 | `chmod 644 /system/priv-app/StarRange/StarRange.apk` | APK 权限 |
| 7 | `printf '%s\n' … > /system/etc/permissions/privapp-permissions-starrange.xml` | 写**独立**白名单（`CAR_VENDOR_EXTENSION` / `CAR_MILEAGE` / `CAR_DYNAMICS_STATE`），**不动 OEM 原白名单** |
| 8 | `chmod 644 /system/etc/permissions/privapp-permissions-starrange.xml` | 白名单权限 |
| 9 | `chmod 755 /data/data/com.sgmw.lingos.setting /data/data/com.sgmw.lingos.setting/databases` | 放行 OEM 能耗库父目录 |
| 10 | `chmod 644 /data/data/com.sgmw.lingos.setting/databases/energycenter*` | 放行能耗库（含 -wal / -shm） |
| 11 | `echo SELF_INSTALL_OK` | 校验整条链路输出，缺失则报错并提示回退方式 B |
| 12 | `reboot` | 重启，让 SystemConfig 重新解析白名单、PackageManager 按系统应用重新授权 |

### 注意

- **已存在系统副本时方式 A 不适用**：若车机已经用方式 B 装过 `/system/priv-app/StarRange/StarRange.apk`，普通安装的同签名副本会被系统副本遮蔽，且替换系统 APK 需要 root 写入。重装 / 升级请直接走方式 B。
- `SelfInstall` 只在 `API <= 28` 且 `CAR_VENDOR_EXTENSION` 缺失时弹窗；权限已具备时静默跳过。Android 13 星光上不会触发。
- 方式 A 的弹窗 → 提权 → 重启链路本身**未单独实车复测**；其命令列表与方式 B 等价。若点了一键完成适配但没有重启或重启后仍无数据，直接按方式 B 重新部署。

---

## 方式 B：电脑端一键脚本（已实车验证）

适用：车机已开 5557 无线 ADB、`adbd` 为 root，电脑与车机网络互通。需要 **Python 3** 与 `adb`（脚本优先用 `ADB` 环境变量；否则若存在 `C:\Android\Sdk\platform-tools\adb.exe` 用它，再否则用 PATH 里的 `adb`）。

### 1) 首次部署：合并白名单 + 部署 APK

```bash
# ① 拉取车机完整白名单（必须拉完整文件，不能只推片段）
adb -s <车机IP>:5557 pull /system/etc/permissions/privapp-permissions-platform.xml \
    tools/yunduo/privapp-permissions-platform.xml

# ② 把 StarRange 权限节点合并进完整白名单（幂等，可重复执行）
python tools/yunduo/merge_whitelist.py

# ③ 部署 APK + 白名单并重启（--whitelist 才会推白名单并重启）
STARRANGE_APK=prebuilt/YunduoRange-v1.0.2.apk \
python tools/yunduo/install_privapp.py --whitelist --host <车机IP> --port 5557
```

`install_privapp.py` 依次执行：`adb connect` → 打印 fingerprint → `mount -o remount,rw /` → `push APK 到 /system/priv-app/StarRange/StarRange.apk` →（带 `--whitelist` 时）`push 白名单到 /system/etc/permissions/privapp-permissions-platform.xml` → `chmod` →（带 `--whitelist` 时）`reboot` 并轮询 `sys.boot_completed`，最多等 180 s → 放行 energycenter DB → `pm grant CAR_SPEED/CAR_ENERGY`、`appops`（对已移除的悬浮窗无影响，保留为兼容）→ 清 logcat → 重启应用 → 打印授权、`Car probe`、`EnergyCenter` 与 `RangeService` 采样。

> `--whitelist` 会推送**整个** `privapp-permissions-platform.xml`。改动它之前请确认 `tools/yunduo/privapp-permissions-platform.xml` 是从当前车机拉下来的最新完整文件，否则可能丢掉其它应用的权限节点。**若不想动 OEM 原白名单**，用方式 C 写独立的 `privapp-permissions-starrange.xml`，或直接用方式 A。

### 2) 后续更新 APK（只换包，不动白名单、不重启）

```bash
STARRANGE_APK=prebuilt/YunduoRange-v1.0.2.apk \
python tools/yunduo/install_privapp.py --host <车机IP> --port 5557
```

### 3) 实车验收（21 项，只读）

```bash
python tools/yunduo/verify_yunduo.py --host <车机IP> --port 5557
```

结束时最后一行应为 `VERDICT: CAR_DATA_OK`。脚本会自动把窗口切到「行程汇总」再抓 UI 层级（能耗页曲线动画期间 `uiautomator dump` 会报 `could not get idle state`，属正常现象）。验收报告默认写到 `tools/yunduo/verify_result.txt`，可用 `--out` 改路径。

21 项清单：

1. ADB 连通（`state=device` 且 `boot=1`）
2. `/system/priv-app/StarRange/StarRange.apk` 存在且 SHA-256 与本地 APK 一致
3. `/system/etc/permissions/privapp-permissions-platform.xml` 或 `privapp-permissions-starrange.xml` 含 `com.sgmwstarlight.starrange` 与 `CAR_VENDOR_EXTENSION`
4–8. `CAR_VENDOR_EXTENSION` / `CAR_MILEAGE` / `CAR_INFO` / `CAR_SPEED` / `CAR_ENERGY` 均已授予
9. `RangeService` 采样有效（`soc` / `odo` / `remaining`）
10. 近 20 km 平均电耗已读取（logcat `EnergyCenter recent20=…`）
11. 近期电耗按最近 50 km OEM 口径校准（`avg` 与 `recent20` 偏差 <30%，`windowKm ≈ 50`）
12. 预估续航按融合电耗估算（`rate` 与 `energyKm ≈ 100×usable/rate`；BMS 可用电量被拒时走 SOC 兜底，`remaining > 0`）
13. 云朵挡位映射与驻车功率有效（`gear ∈ {10,12,14}` 且 `power > 0`）
14. 空调与设备估算已学习（`auxKw > 0`）
15. OEM 累计电量计数器已接入（`out=… in=0.00`，`out > 1 kWh`）
16. 行程能耗与消耗续航口径自洽（`行驶能耗` 在 3–30 且与融合同量级；`消耗续航 ≈ 100×kWh/融合电耗`）
17. 本月消耗电量与里程口径自洽
18. 长期平均电耗与 OEM 口径自洽（`historyKm ≥ 10`，与近 20 km 偏差 <50%）
19. `HVAC_CURRENT_POWER` 可读
20. 顶部状态栏无遮挡（标题 `行程与能耗` 的 y ≥ 102）
21. 近 30 秒 logcat 无本应用 `FATAL EXCEPTION`

---

## 方式 C：手动 adb 命令

适合想完全掌控每一步的人。核心只有三件事：**放 APK 到 priv-app、给权限白名单、放行能耗库**。

### 1) 写入独立白名单（推荐，不动 OEM 文件）

`SystemConfig` 会读取 `/system/etc/permissions/` 下的所有 `*.xml`，因此写独立文件即可：

```bash
adb -s <车机IP>:5557 shell "mount -o remount,rw /"
adb -s <车机IP>:5557 shell "mkdir -p /system/priv-app/StarRange"
adb -s <车机IP>:5557 push prebuilt/YunduoRange-v1.0.2.apk /system/priv-app/StarRange/StarRange.apk
adb -s <车机IP>:5557 push tools/yunduo/privapp-permissions-starrange.xml /system/etc/permissions/privapp-permissions-starrange.xml
adb -s <车机IP>:5557 shell "chmod 755 /system/priv-app/StarRange; chmod 644 /system/priv-app/StarRange/StarRange.apk /system/etc/permissions/privapp-permissions-starrange.xml"
adb -s <车机IP>:5557 shell "chmod 755 /data/data/com.sgmw.lingos.setting /data/data/com.sgmw.lingos.setting/databases; chmod 644 /data/data/com.sgmw.lingos.setting/databases/energycenter*"
adb -s <车机IP>:5557 reboot
```

独立白名单文件内容（`tools/yunduo/privapp-permissions-starrange.xml`）：

```xml
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <privapp-permissions package="com.sgmwstarlight.starrange">
        <permission name="android.car.permission.CAR_VENDOR_EXTENSION"/>
        <permission name="android.car.permission.CAR_MILEAGE"/>
        <permission name="android.car.permission.CAR_DYNAMICS_STATE"/>
    </privapp-permissions>
</permissions>
```

重启后检查：

```bash
adb -s <车机IP>:5557 shell dumpsys package com.sgmwstarlight.starrange | grep -E "codePath|CAR_VENDOR_EXTENSION|CAR_MILEAGE"
# 期望 codePath=/system/priv-app/StarRange 且 granted=true
adb -s <车机IP>:5557 shell am start -n com.sgmwstarlight.starrange/.MainActivity
adb -s <车机IP>:5557 shell dumpsys activity service com.sgmwstarlight.starrange/.RangeService
```

### 2) 手动放行 OEM 能耗库

```bash
adb -s <车机IP>:5557 shell "chmod 755 /data/data/com.sgmw.lingos.setting /data/data/com.sgmw.lingos.setting/databases"
adb -s <车机IP>:5557 shell "chmod 644 /data/data/com.sgmw.lingos.setting/databases/energycenter*"
```

读不到该库时 App 不会崩：近 20 km 电耗回退为 `—`，预估续航回退上游融合学习算法。

### 3) 先看看车机有哪些可用数据（可选）

```bash
# 纯反射全量读 VHAL 属性并输出可用清单（只读）
python tools/yunduo/probe_yunduo.py --adb --host <车机IP> --port 5557

# 每秒监测：VHAL 变化项 + StarRange 采样 + 电源，写入 CSV / JSON（只读）
python tools/yunduo/monitor_yunduo.py --host <车机IP> --interval 1 --duration 300
```

---

## 卸载与回滚

### 卸载（恢复出厂状态）

```bash
adb -s <车机IP>:5557 shell "mount -o remount,rw /"
adb -s <车机IP>:5557 shell "rm -rf /system/priv-app/StarRange /system/etc/permissions/privapp-permissions-starrange.xml"
adb -s <车机IP>:5557 shell "rm -f /data/app/*/com.sgmwstarlight.starrange*/base.apk; pm uninstall com.sgmwstarlight.starrange"
adb -s <车机IP>:5557 reboot
```

若当初用方式 B 把节点合并进了 `privapp-permissions-platform.xml`，还要从该文件中删掉 `<privapp-permissions package="com.sgmwstarlight.starrange">…</privapp-permissions>` 块（用 `python` 正则删除后 `push` 回原位，或直接用当初拉取前的备份覆盖）：

```bash
# 删除合并进去的节点（在电脑上操作 tools/yunduo/privapp-permissions-platform.xml 后推回）
adb -s <车机IP>:5557 shell "mount -o remount,rw /"
adb -s <车机IP>:5557 push tools/yunduo/privapp-permissions-platform.xml /system/etc/permissions/privapp-permissions-platform.xml
adb -s <车机IP>:5557 shell "chmod 644 /system/etc/permissions/privapp-permissions-platform.xml; reboot"
```

`energycenter` 库的 `chmod` 只是放宽读取权限，不回滚也不影响车机；想严格还原可执行 `chmod 660 /data/data/com.sgmw.lingos.setting/databases/energycenter*`。应用自己的统计数据在 `/data/data/com.sgmwstarlight.starrange/`，随卸载一起删除。

### 回滚到上一版 APK

`prebuilt/` 只保留当前发布版本；回滚请用你自己留存的旧 APK 执行方式 B 的“后续更新”命令，再 `reboot` 让包重新扫描。

---

## 故障排查

| 现象 | 原因 | 处理 |
|---|---|---|
| `adb connect` 报 `cannot connect to <IP>:5557` | 车机没开无线 ADB / 网络不通 / 端口不是 5557 | 车机设置里打开无线 ADB；电脑与车机确认互通；`ping <车机IP>` |
| `shell id` 不是 `uid=0` | 固件是 `user` 版本或 adbd 非 root | 本方案依赖 root adbd，`user` 固件无法写入 priv-app；换回方式 A 不可行，需要先取得 root |
| 点「一键完成适配」提示「车机调试服务未以 root 运行」 | 同上 | 同上 |
| 提示「系统授权命令执行失败，请用电脑运行一键安装脚本」 | 某条命令没执行成功（常见：分区没 remount rw、`cp` 失败） | 改用方式 B，看 `install_privapp.py` 哪一步报错 |
| 重启后应用闪退 | 装成了普通应用但系统版本不对 / 残留旧包 | `adb logcat -d -s AndroidRuntime:E` 看崩溃点；确认 `codePath=/system/priv-app/StarRange`；重走方式 B |
| 应用能开但「近期电耗」显示 `—` | `energycenter` 库读不到（权限或路径不对） | 重做第 2) 步的 `chmod`；`adb logcat -d -s StarRange:V \| grep EnergyCenter` 看报错 |
| 状态栏 / 顶部标题被遮挡 | 系统上报的 top inset 为 0 且 `status_bar_height` 取不到 | 确认是云朵（102 px）；本版已按该高度避开 |
| `verify_yunduo.py` 的 `顶部状态栏无遮挡` 失败且输出 `title not found` | 当前停留在能耗页，图表在动画，`uiautomator dump` 失败 | 手动把应用切到「行程汇总」再跑；新版脚本会自动切换并重试 4 次 |
| `verify_yunduo.py` 报 `priv-app 部署与哈希一致` FAIL | 本地 prebuilt APK 与车机上部署的不是同一个文件 | 用 `--apk` 指向车机上实际部署的 APK，或重新部署当前 prebuilt |
| 提示 `missing --host <车机IP>` | 工具脚本必须显式给车机地址 | 加 `--host <车机IP>`（或设 `ADB_HOST`） |
| `merge_whitelist.py` 报 `missing full whitelist` | 没先 `adb pull` 完整白名单 | 按方式 B 第 1) 步先拉取 |
| 安装后数据从 0 开始 | 安装 / 重装会从当下开始累计，历史里程无法补回 | 正常行为；之后覆盖安装保留统计 |

## 日志与状态速查

```bash
# 服务状态（soc / odo / gear / power / out / recent / historyAvg / monthKWh ...）
adb -s <车机IP>:5557 shell dumpsys activity service com.sgmwstarlight.starrange/.RangeService
# 最近 300 行行程日志
adb -s <车机IP>:5557 shell dumpsys activity service com.sgmwstarlight.starrange/.RangeService log 300
# 全量 VHAL 读数（只读）
adb -s <车机IP>:5557 shell dumpsys activity service com.sgmwstarlight.starrange/.RangeService vhal
# 应用日志
adb -s <车机IP>:5557 logcat -d -s StarRange:V AndroidRuntime:E
```
