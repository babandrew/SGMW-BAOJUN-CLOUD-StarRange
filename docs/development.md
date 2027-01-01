# 开发指南

[返回 README](../README.md)

## 1. 环境依赖

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 17 | `javac --release 8` 产出 Java 8 字节码 |
| Android SDK Build-Tools | **36.0.0**（云朵版实际使用；脚本默认 34.0.0） | `aapt2` / `d8` / `zipalign` / `apksigner` |
| Android SDK Platform | **android-36**（云朵版实际使用；脚本默认 android-33） | 提供 `android.jar`；`optional/android.car.jar` 仅用于编译期类型（代码不硬引用） |
| Python | 3.8+ | `tools/yunduo/*.py` |
| adb | 任意近期版本 | 部署与验收（`ADB` 环境变量可覆盖；Windows 默认探测 `C:/Android/Sdk/platform-tools/adb.exe`） |

不依赖 Gradle，`build.sh` 直接调 `aapt2 → javac → d8 → zipalign → apksigner`。

## 2. 构建

```bash
# 离线单元测试（不需要车机、不需要 Android SDK）
./tests/run.sh
# → OK  464 assertions and driving replays

# Linux / macOS（默认 Build-Tools 34.0.0 + Platform android-33）
./build.sh

# Windows MSYS bash（已在云朵项目验证）
ANDROID_HOME=/c/Android/Sdk BUILD_TOOLS=36.0.0 \
  PLATFORM='C:\Android\Sdk\platforms\android-36' \
  STARRANGE_KEYS='C:\Users\<你>\...\YunduoRange\build\keys' \
  OUT="$PWD/prebuilt/YunduoRange-v1.0.2.apk" bash build.sh
```

`build.sh` 行为：

1. `aapt2 compile res/` + `link` 生成 `base.apk` 与 `R.java`（manifest 包名 `com.sgmwstarlight.starrange`）。
2. `javac --release 8 -cp android.jar:android.car.jar` 编译 `src/**/*.java` 与 `R.java`。
3. `d8 --min-api 25` 生成 `classes.dex`，并入 `base.apk`。
4. `zipalign -f 4`。
5. 签名：密钥目录 `STARRANGE_KEYS`（默认 `~/.android/StarRange`），首次构建自动 `keytool` 生成 `release.p12`（RSA 3072，`CN=StarRange`）与随机口令 `pass`；`apksigner sign --v4-signing-enabled false`；`apksigner verify`。
6. 输出 `OUT`（默认 `dist/StarRange.apk`）并在同目录写 `SHA256SUMS`。

> 签名密钥不入库（`.gitignore` 排除 `*.p12` / `*.jks` / `*.keystore`）。`prebuilt/YunduoRange-v1.0.2.apk` 由项目自有密钥（`CN=StarRange`）签名；自行构建会生成不同密钥，**覆盖安装前必须先卸载系统副本**，否则签名冲突。

当前发布包校验值：

```text
10cf70c3a583de7bf169b01db3da194dc5505a5044272c5d4d1fa4bcedda1664 *YunduoRange-v1.0.0.apk
e1d177b48b1fc643d2613296acac9bcc8a11f5f6ba34aeaa2146b0beb519587e *YunduoRange-v1.0.2.apk
```

（`prebuilt/SHA256SUMS` 与此一致。）

## 3. 单元测试

`tests/run.sh` 只编译与 Android 无关的纯逻辑类 + `tests/RangeTest.java`：

```text
Sample RangeModel Reading RecentEnergy EnergyHistory BatteryFlow TripLog Journey AdbShell
```

覆盖块（`RangeTest.java`）：

| 测试方法 | 覆盖内容 |
|---|---|
| `gauge` `day` `learning` `parked` `energy` `dynamic` `longTerm` | 表显、日志、学习曲线、驻车、能量域、动态收敛、长期记忆衰减 |
| `monthly` `monthCalibration` `recentCalibration` `historyCalibration` `calibrationEpoch` | 跨月、**本月 / 最近 50 km / 长期平均 OEM 校准**、**校准后重新对齐与旧状态迁移**（云朵新增） |
| `regeneration` `upgrade` `firstLaunch` `coldNight` `energyDomain` | 回收、状态升级、首启、冷夜、能量域边界 |
| `journeys` `tripLog` | 行程分项、`cltcKm` 口径、行程日志 |
| `adbShell` | `AdbShell` 协议解析与多 socket 名称解析 |

当前断言数 **464**（移除悬浮窗 `BarVisibility` 组件后比上游 508 少 54 条；v1.0.2 新增 `recentCalibration()`、`historyCalibration()`、`calibrationEpoch()` 共 10 条覆盖云朵窗口校准与迁移）。修改算法请同步测试，保持 `OK  <N> assertions` 通过。

## 4. 源码地图（22 个文件，约 4,000 行）

所有源码在 `src/com/sgmwstarlight/starrange/`：

| 文件 | 行数 | 职责 |
|---|---:|---|
| `RangeModel.java` | 598 | 核心模型：采样校验、日/月/行程周期、电耗学习（先验+长期+近期，上游融合）、预估续航（`rate()` / `remainingKm()` / `fullKm()`）、四处校准（`calibrateMonth` / `calibrateRecent` / `calibrateHistory` / `Journey.calibrate`）、`ESTIMATE_EPOCH` 迁移、二进制持久化 |
| `VehicleReader.java` | 351 | 车辆读数：**全反射** `CarPropertyManager`，云朵 VHAL 映射、挡位/功率回退、`probe()` 全量 dump |
| `Journey.java` | 337 | 本次行程 / 自上次充电后 `Span`/`Bin`/`Part` 累计、分项估算（驱动/空调/回收/驻车）、`calibrate()` 幂等缩放、`snapshot(model)` |
| `MileageUi.java` | 319 | UI 工具箱：夜/日主题色、字体、矢量 glyph Path（`ROUTE/WHEEL/BATTERY/...`）、`text/line/mark/gap/lp/weighted/touch/round` 等布局辅助 |
| `EnergyChart.java` | 311 | 能耗页曲线：续航/能耗双模式、柱状+折线、游标点按/滑动交互、平均参考线 |
| `SummaryPage.java` | 256 | 行程汇总页：顶部预估/CLTC、本次行程、自上次充电后、生涯总计+徽章、近期电耗、当日、本月 |
| `EnergyPage.java` | 250 | 行程能耗页：范围下拉、三项大数、续航/能耗切换、曲线、分项表（占比条）与提示 |
| `RangeService.java` | 259 | 前台服务：采样循环（0.5/1/10 s）、注入 OEM 计数器、四处校准入口（行程 / 本月 / 最近 50 km / 长期）、落盘、`dumpsys [vhal\|log N]` |
| `MainActivity.java` | 208 | Activity：顶部 inset 避让（102 px）、日夜栏色反射、能耗说明浮层、1 s 刷新循环、首次启动触发 `SelfInstall` |
| `AutoGrant.java` | 159 | adbd 命令传输层：TCP `127.0.0.1:5557` / 共享他人 localabstract / 临时拉起本机 socket、`cleanUp()` |
| `EnergyCenterReader.java` | 196 | OEM 能耗库：复制后只读打开（先清旧 WAL）、30 s 缓存 `{recent20, latestX, total_y}`、`kwhBetween(startX)` 带窗口边界、`availableRate()` 曲线全段均值、权限自愈 `chmod 644`（60 s 限频） |
| `SelfInstall.java` | 135 | 云朵首次启动「一键完成适配」：12 条固定命令 + `id`/`SELF_INSTALL_OK` 校验 + 重启 |
| `RecentEnergy.java` | 122 | 最近 50 km 滚动桶；`calibrate(targetRate)` 缩放（0.5–3） |
| `TripLog.java` | 112 | 行程日志（每公里一行 + 事件行，1 MiB 轮换），供 `dumpsys … log` |
| `Dashboard.java` | 110 | 主界面骨架：左 rail 两项导航（行程汇总 / 行程能耗）+ 右 deck 两页切换 |
| `BatteryFlow.java` | 89 | 功率梯形积分 + 计数器对账分支（`Sample.discharge` 有效时按计数器增量对账） |
| `EnergyHistory.java` | 83 | 长期电耗记忆窗口（`MEMORY_KM` 衰减）；`calibrate(net)` 覆盖净电量 |
| `AdbShell.java` | 81 | 最小 adb 协议客户端（OPEN/WRTE/CLSE）与 `localNames()` 解析 |
| `TripStore.java` | 69 | 模型 / 行程 / 日志的持久化与读写 |
| `Reading.java` | 52 | 给 UI 的不可变读数快照（remaining / instrument / avg / today / since / monthly / used / odometer …） |
| `Sample.java` | 19 | 一次采样数据（soc、rawSoc、odo、gear、kw、discharge、recovery、时间、状态位） |
| `Boot.java` | 19 | 开机 / 应用更新广播 → `RangeService.startForegroundService` |

数据流：

```text
VehicleReader.sample() ─┐
EnergyCenterReader ─────┤
                        ▼
RangeService.sample() ──► RangeModel.accept(s) ──► Reading / Journey snapshot
     │  (注入 OEM 计数器、recent20)        │
     │                                    ├─► TripStore.save() 持久化
     └─ 每个新曲线点：Journey.calibrate()、model.calibrateMonth()、
        model.calibrateRecent()、model.calibrateHistory()
                                          │
MainActivity 每 1 s ──► Dashboard.update(Reading, Journey.Snapshot) ──► SummaryPage / EnergyPage
```

## 5. 适配约束（改代码前必读）

1. **禁止 `android.car` 编译期硬引用**：所有 Car API 通过 `VehicleReader` 反射访问；`AndroidManifest.xml` 里 `<uses-library android:name="android.car" android:required="false"/>` 仅声明可选。
2. **禁止直接调用 API 29 / 30 方法**（`WindowInsetsController`、`GradientDrawable.setPadding`、`CarServiceLifecycleListener` 等）：Android 9 上会 `NoSuchMethodError`。需要时用反射 + API<30 回退。
3. **`dumpsys` 输出是验收契约**：`verify_yunduo.py` 用正则读取 `soc=… odo=… remaining=…`、`gear=… power=…kW`、`auxKw=…`、`out=… in=0.00`、`| since km=… measured=… kWh=…`、`monthKm=… monthKWh=…`、`historyKm=… historyAvg=…`、`usable=… energyKm=… rate=… windowKm=… avg=… historyAvg=…`、`EnergyCenter recent20=…`。改字段名或顺序必须同步改脚本与测试。
4. **校准三原则**：幂等（目标值/当前值）、限幅（0.5–3）、数据不可得时返回 `NaN` 而不是 0；窗口越界（`baseX − startX > 0.5 km`）不校准。
5. **不新增权限**：当前 manifest 只有 Car 五项 + `RECEIVE_BOOT_COMPLETED` + `FOREGROUND_SERVICE` + `INTERNET`（仅 127.0.0.1 自举用）。悬浮窗与使用情况访问已随组件移除。
6. **系统路径改动要四处同步**：`SelfInstall.java`（命令列表）、`tools/yunduo/privapp-permissions-starrange.xml`、`tools/yunduo/install_privapp.py`、`tools/yunduo/verify_yunduo.py`。

## 6. 部署与验收流程

```bash
# 1) 部署（只换 APK，不推白名单、不重启）
STARRANGE_APK=prebuilt/YunduoRange-v1.0.2.apk \
python tools/yunduo/install_privapp.py --host <车机IP> --port 5557

# 2) 实车验收（21 项只读）
python tools/yunduo/verify_yunduo.py --host <车机IP> --port 5557 \
        --apk prebuilt/YunduoRange-v1.0.2.apk --out verify_result.txt

# 3) 可选：只读监测 / 全量 VHAL 探测
python tools/yunduo/monitor_yunduo.py --host <车机IP> --interval 1
python tools/yunduo/probe_yunduo.py --adb --host <车机IP> --port 5557
```

- `verify_yunduo.py --apk` 默认取 `prebuilt/` 下第一个 `.apk`（或 `STARRANGE_APK`）；`--host` 必填（或 `ADB_HOST`）。
- 验收脚本先 `am start … -a …SHOW_MILEAGE` 把窗口切到「行程汇总」再抓 UI 层级并重试 4 次，因为能耗页曲线动画期间 `uiautomator dump` 会返回 `could not get idle state`。
- 部署完即可见的变化：`dumpsys package` 的 `codePath=/system/priv-app/StarRange`、`CAR_VENDOR_EXTENSION: granted=true`；`dumpsys activity service …/.RangeService` 一行诊断含 `recent`、`out`、`historyAvg` 等。
- `install_privapp.py` 里的 `appops set SYSTEM_ALERT_WINDOW / GET_USAGE_STATS` 是上游遗留的兼容步骤，对已去掉悬浮窗的版本无副作用，可忽略。

## 7. 发布流程

1. 改 `AndroidManifest.xml` 的 `versionCode`（+1）与 `versionName`（如 `1.0.2`）。
2. 更新 `CHANGELOG.md`。
3. `./tests/run.sh` 通过（断言数若变化，同步 README / 本文 / `docs/algorithm.md`）。
4. 构建到 `prebuilt/YunduoRange-v<version>.apk`，确认 `prebuilt/SHA256SUMS` 只有当前包（旧包移出或改名归档）。
5. 部署到实车 → `verify_yunduo.py` 21 项全 PASS → 把脱敏后的输出存为 `docs/verification-<日期>.txt`。
6. 截图更新到 `screenshots/yunduo/`（`summary.png` / `energy-use.png` / `energy-range.png`）。
7. 提交并打 tag：`git tag -a v<version> -m "…" && git push --tags`；GitHub Release 附件上传 APK 与 `SHA256SUMS`，正文引用 CHANGELOG。

## 8. 上游及历史

- 上游仓库：<https://github.com/Echan1208/SGMW-Starlight_StarRange>（`main`，v0.1.1，commit `101b199`）。
- 本仓库是独立仓库而非上游分支：包含云朵适配全部代码，并在 v1.0.0 中去掉悬浮窗组件与设置页。上游源码结构、算法文档（`docs/algorithm.md`）保留作参考。
- 早期在 fork 工作区里按 commit 递进开发（API 兼容 → 状态栏避让 → priv-app 与 VHAL → 近 20 km → 自举 → 行程/本月/长期三次口径校准 → 去署名 → 去设置与组件），对外发布时整理为 `v1.0.0` 单一提交。
