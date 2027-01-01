# 云朵车机适配技术笔记（Android 9 / MT8666）

[返回 README](../README.md)

本仓库把上游 [StarRange](https://github.com/Echan1208/SGMW-Starlight_StarRange)（五菱星光 / Android 13）移植到 **宝骏云朵**，并裁剪为纯统计版。上游为 MIT 协议，版权归原作者 Echan1208；本适配同样按 MIT 提供。

> 车主个人作品，与五菱 / 宝骏官方无关。续航与能耗均为估算，不构成行车依据。

## 1. 环境差异

| 项目 | 上游（五菱星光） | 云朵适配 |
|---|---|---|
| 车机 SoC / 系统 | Android 13 | MTK MT8666，**Android 9 / API 28 / arm64-v8a**，`ro.build.type=userdebug` |
| Car 框架 | `android.car.jar` 随 SDK 提供 | `/system/framework/android.car.jar`，Vehicle HAL HIDL 2.0 |
| 车辆信号 | 星光 F511C 厂商属性 | 云朵 `SGMWCarService.apk` 自定义属性（382 个注册，实测 58 个活跃） |
| 权限 | 普通安装 + 组件权限一键开启 | `signature\|privileged`，需 `/system/priv-app/` + 白名单 |
| 屏幕 | 1920×1080 / 160 dpi | 同分辨率，状态栏高 **102 px** |
| 能耗数据 | 车辆信号融合 | OEM Room 库 `com.sgmw.lingos.setting / energycenter` |
| 形态 | 全屏页 + 状态栏/侧栏悬浮组件 + 设置页 | **仅两个全屏页：行程汇总 / 行程能耗**（组件与设置页已移除） |

整机 QEMU 模拟不可行（缺 MT8666 板级模型、DTB 与外设仿真），因此适配全程以「固件解包静态分析 + 实车无线 ADB」验证。车机无线 ADB：端口 `5557`，`adbd` 为 root。

## 2. 修复清单

### 2.1 API 兼容（闪退根因）

| 崩溃点 | 上游用法 | 修复 |
|---|---|---|
| `MainActivity` | API 30 `WindowInsetsController` / `WindowInsets.Type` | 反射调用，API<30 回退 `View.setOnApplyWindowInsetsListener` |
| 悬浮窗（已删除） | `LayoutParams.setFitInsetsTypes` | 随组件一并移除 |
| `Dashboard.java` | API 29 `GradientDrawable.setPadding(IIII)`（实车 `NoSuchMethodError`） | 随设置页移除；需要的圆角改用 `round()` + 布局 padding |
| `VehicleReader` | API 29 `CarServiceLifecycleListener` | API 28 `ServiceConnection` + 反射 `Car.connect()`（`createCar(Context, ServiceConnection, long)` 不会自动连接） |
| `VehicleReader` | `android.car` 编译期硬引用 | 全部反射，避免 Android 9 上类加载失败 |

**顶部标题被状态栏遮挡**：Android 9 `getSystemWindowInsetTop()` 恒返回 0；`MainActivity.applyTopInset()` 在 `OnPreDraw` 检测根视图 `location[1]==0` 时按 `status_bar_height`（102 px）设 `paddingTop`，实测标题 y=126 ≥ 102。

### 2.2 priv-app 权限

`CAR_VENDOR_EXTENSION` 属 `signature|privileged`，不需要 SGMW 平台私钥：

- 安装到 `/system/priv-app/StarRange/StarRange.apk`；
- 两种白名单方式：
  - **独立文件**（自举 / 手动）：`/system/etc/permissions/privapp-permissions-starrange.xml`。`SystemConfig` 会读取该目录下所有 `*.xml`，不动 OEM 原文件；
  - **合并**（电脑脚本 `--whitelist`）：把 `<privapp-permissions package="com.sgmwstarlight.starrange">` 节点合并进完整 `/system/etc/permissions/privapp-permissions-platform.xml`（必须用 `merge_whitelist.py` 合并，**不可只推片段覆盖**）。
- 节点内容：`CAR_VENDOR_EXTENSION`、`CAR_MILEAGE`、`CAR_DYNAMICS_STATE`（见 `tools/yunduo/privapp-permissions-starrange.xml`）。
- 运行前提：`adb root`、SELinux Permissive、`/` remount rw。

### 2.3 云朵 VHAL 属性映射

`VehicleReader` 按语义映射（实测基于 194 次采样、约 1.46 km 行车 + 后续多日驻车/行车日志）：

| 数据 | VHAL 属性 ID | 实测范围 / 缩放 |
|---|---|---|
| 车速 | `0x21405019 CAR_SPEED` | 0–2289，0.01 km/h |
| 挡位 | `0x21405021 CURRENT_GEAR` | 1=D、2=R、3=P → 内部 12/14/10 |
| 瞬时功率 | `0x21605046 VEC_CURRENT_POWER` | −9.1 ~ +13.2 kW（**只含驱动端**） |
| 电流 | `0x21605058 VEC_INSTANT_CURRENT` | −26.3 ~ +47.9 A，负=回馈 |
| 电压 | `0x21605057 VEC_CURRENT_VOLTAGE` | 322.4–326.7 V |
| SOC | `0x21405018 ENERGY_SOC_VALUE` | 整数 %，1% 步进 |
| 可用电量 | `0x21605132 AVAILABLE_BATTERY_ENERGY` | 约 39–44.7 kWh（随电量/温度） |
| 总里程 | `0x21605138 PERF_ODOMETER` | 0.0001 km 步进 |
| 仪表续航 | `0x21605044 REMAIN_ODO` | km（CLTC 376 等） |
| 加速 / 制动踏板 | `0x21405122` / `0x21705121` | 原始刻度 / 0–1 |
| 方向盘转角 | `0x21605129` | 0.0625 量化，度 |
| 上电状态 | `0x21405197 VEHICLE_STATE_READY` | 0/1，采样门控 |
| 空调当前功率 | `0x21415047 HVAC_CURRENT_POWER` | 空调关时 `[0]` |

其它要点：

- **`busReady()` 语义与星光相反**，按云朵实际电平判断；
- **status 校验只拒绝 `STATUS_ERROR=2`**，不能按 `STATUS_AVAILABLE` 过滤，否则有值也读不到；
- **P 挡 `VEC_CURRENT_POWER` 恒报 0**，用 `V×I` 兜底得到真实待机功率（实测 0.228–0.261 kW），`auxKw` 学习到 0.24–0.26 kW；
- 完整属性清单（382 项命名）：`tools/yunduo/yunduo_vhal_named.txt`；运行时全量主动读：`python tools/yunduo/probe_yunduo.py --adb --host <车机IP> --port 5557`，或 `dumpsys activity service com.sgmwstarlight.starrange/.RangeService vhal`。

### 2.4 能耗数据源与四处口径校准

详见 [数据口径与校准原理](calibration.md)，这里只列要点与实车对比：

- **近 20 km 平均电耗（仅用于日志对账）**：`energycenter` 库 `Point` 表，`recent20 = (total_y_last − total_y_first) / (x_last − x_first) × 100`；DAC 需放开：父目录 755、db 644。车机在部分重启 / Room checkpoint 后会重置为 660，v1.0.2 起 `EnergyCenterReader` 经本机调试服务自动 `chmod 644` 自愈（60 s 限频）。
- **预估续航 / 近期电耗**：沿用上游融合结构——`RangeModel.rate()` 用「先验 + 长期 + 最近 50 km 滚动窗口」融合，`Reading.avg` 显示 `RecentEnergy` 最近 50 km。云朵上长期平均与最近 50 km 窗口分别在每个新曲线点用 `Point.total_y` 的同里程差分校准（`calibrateRecent` / `calibrateHistory`）；不校准时功率积分偏低约 35%（v1.0.1 实测近期电耗 8.57 vs OEM 12.8）。
- **行程电耗**：`VEC_CURRENT_POWER` 只报驱动端，`BatteryFlow` 积分只有 OEM 净电量约 65%；`cltcKm` 原用 SOC 掉格 × CLTC 标度被放大约 2.3 倍。修复：用 `Point.total_y` 填 `s.discharge` 走计数器对账；每个新曲线点 `Journey.calibrate()` 幂等缩放分项；`Part.cltcKm = 100 × kwh ÷ 当前电耗率`。
- **本月消耗电量**：改由 `EnergyCenterReader.kwhBetween(oemX − monthlyKm)` + `RangeModel.calibrateMonth()`；`kwhBetween` 有 `baseX − startX > 0.5 km` 边界，避免窗口超出曲线保留范围时把旧行驶算进本月。
- **长期平均（图表「平均」）**：`RangeModel.calibrateHistory()` → `EnergyHistory.calibrate()` 用 OEM 计数器差分覆盖净电量；历史里程超出曲线保留的 ~100 km 时用 `EnergyCenterReader.availableRate()` 的全段平均电耗缩放。

实车对比（修复前 → 修复后）：

| 页面 / 字段 | 修复前 | 修复后 |
|---|---|---|
| 自上次充电后 | 9.1 km / 3.9 km / 7.9 kWh/100km | 4.1 km / 3.9 km / 13.9 kWh/100km |
| 本次行程 | 4.6 km / 2.5 km / 8.2 kWh/100km | 2.7 km / 2.5 km / 14.8 kWh/100km |
| 本月消耗电量（8.8 km） | 1.5 kWh（约 17 kWh/100km，偏高 20–25%） | 与 OEM 差分一致 |
| 长期平均（30.5 km） | 8.66 kWh/100km | 13.33 kWh/100km |
| 近 20 km 电耗 / 预估续航（旧口径） | — | 12.49 kWh/100km → 312 km（CLTC 376） |

> 这些数字均来自同一辆云朵不同时间的实车截图/验收输出，见 `docs/verification-2026-12-29.txt` 与 `screenshots/yunduo/`。

### 2.5 安装与自举

- **方式 A 单 APK 自举**：`SelfInstall` 首次启动弹窗，点「一键完成适配」后经车机自带 adbd（`127.0.0.1:5557`，root）执行 12 条命令：remount rw → 复制自身到 `/system/priv-app/StarRange/` → 写独立白名单 XML → 放行 `energycenter` DB → `echo SELF_INSTALL_OK` 校验 → `reboot`。详见 [安装教程](install.md#方式-a单-apk-自举推荐无需电脑)。
- **方式 B 电脑脚本**：`tools/yunduo/install_privapp.py`（remount、push APK、可选推白名单并重启、chmod DB、grant、清 logcat、启动并打印诊断）。**已实车验证**。
- 自举链路只在 API ≤ 28 且 `CAR_VENDOR_EXTENSION` 缺失时触发，其它平台行为不变。

## 3. v1.0.0 的界面裁剪（相对上游）

按车主需求，云朵版**移除了悬浮窗组件与设置页**，只保留两个统计页面：

| 移除项 | 删除的文件 / 代码 |
|---|---|
| 状态栏 / 胶囊 / 侧栏悬浮窗组件 | `Overlay.java`、`SideGauge.java`、`GaugeView.java`、`WallpaperTone.java`、`BarVisibility.java`、`StatusContext.java`、`BluetoothCalls.java` |
| 设置页（显示组件、组件显示内容、组件样式、组件位置、组件学习记录、组件权限） | `Dashboard` 中整页 `SETUP` 分支与预览控件；`MainActivity` 中 `showSetup/showAccess/showGrant/showRecord/permissions/onActivityResult` 等 |
| 悬浮窗 / 使用情况访问权限 | `AndroidManifest.xml` 去掉 `SYSTEM_ALERT_WINDOW`、`PACKAGE_USAGE_STATS` |
| 恢复统计按钮（上游"暂停"残留） | `SummaryPage` 去掉 `resume`；`Boot` 始终启动服务 |
| 渲染测试（依赖组件类） | `tests/render/` |

保留 / 新增：

- `Dashboard`：左侧 rail 只有「行程汇总」「行程能耗」两项 + 右侧两页；
- `RangeService`：不再创建悬浮窗、壁纸取色、语音状态、蓝牙来电监听；只做采样、校准、落盘、`dumpsys`；
- `AutoGrant`：删掉权限授予逻辑，仅保留 adbd 命令传输层（`shell/output/cleanUp`）给 `SelfInstall` 用；
- `SelfInstall`、`EnergyCenterReader`、`Journey`、`RangeModel` 等核心逻辑保持不变；
- `MainActivity`：保留顶部 padding 避让、日夜栏色、能耗说明浮层（ⓘ）、1 秒刷新循环、首次启动 `SelfInstall.maybeOffer()`。

影响：应用不再申请悬浮窗与使用情况访问，状态栏不再常驻显示续航；打开应用即「行程汇总」。单元测试由 508 条变为 **454 条**（删除 `BarVisibility` 相关 54 条）。

## 4. 实车验收（21 项）

`python tools/yunduo/verify_yunduo.py --host <车机IP> --port 5557`，v1.0.0 输出见 `docs/verification-2026-12-29.txt`（`VERDICT: CAR_DATA_OK`）。实车关键值（2026-12-29 22:5x）：

| 项 | 值 |
|---|---|
| SOC / 可用电量 | 82.0% / 39.00 kWh |
| 总里程 | 91,815.9 km |
| 近 20 km 电耗 / 预估续航 / CLTC（旧口径） | 12.49 kWh/100km / 312 km / 376 km |
| 自上次充电后 | 30.48 km，4.045 kWh，13.27 kWh/100km，消耗续航 32.39 km |
| 本月 | 30.48 km，4.064 kWh，13.33 kWh/100km |
| 长期平均 | 13.33 kWh/100km |
| OEM 累计净电量 | 270.48 kWh |
| 挡位 / 驻车功率 / auxKw | 10（P）/ 0.261 kW / 0.24–0.26 kW |
| 顶部标题 y / FATAL | 126 / 0 |
| APK SHA-256 | `10cf70c3a583de7bf169b01db3da194dc5505a5044272c5d4d1fa4bcedda1664` |

## 5. 已知边界

- 近期电耗是最近 50 km 滚动窗口，跑高速 / 山路会按权重带动预估续航变化；停车开空调窗口不更新，但 SOC 与可用电量下降仍实时扣减续航。
- `HVAC_CURRENT_POWER` 可读（空调关闭时 `[0]`），但空调开关 / 风速 / 设定温度等只读属性需 `CONTROL_CAR_CLIMATE`，未放行；「空调与设备」当前由静止功率学习估算。
- `ENVIROMENT_TMTEMPRATURE` 返回 0.0，车机未标定，未使用。
- OEM 计数器把停车期间车机 + 空调 + 低压全部计入「驻车用电」，短途占比会偏高，连续行驶后回落。
- 382 个注册属性中仅 58 个在实测中产生事件；其余需主动 `getProperty` 读取。
- `SelfInstall` 弹窗一键链路未单独实车复测（命令与已验证的方式 B 等价）；已存在系统副本时需先卸载再测。
- 本版无悬浮窗组件；需要状态栏常驻显示请用上游原版。
- 曲线保留范围有限（OEM `Point` 表行数决定）；超出范围时 `kwhBetween` 返回 `NaN` 并跳过校准，不报错。
