# 更新记录

## v1.0.2（2026-12-31）

- **修复近期电耗偏低**：恢复 `RecentEnergy.calibrate()` / `EnergyHistory.calibrate()` 与 `RangeModel.calibrateRecent()` / `calibrateHistory()`，`RangeService` 在每个新 OEM 曲线点把最近 50 km 窗口与长期平均分别锚定到 `Point.total_y` 的区间差分。云朵驱动端功率积分只有真实净电量的约 65%，v1.0.1 回退上游后「近期电耗」读数 8.57 而 OEM 实际为 12.8。
- **修复预估续航**：融合电耗 `rate()` 的长期与最近 50 km 输入回到 OEM 口径（实车 13.00），满电续航由虚高的 458 km 回到约 358 km，SOC 19% 时预估续航由 16.3 km 回到 67.5 km（CLTC 85 km）；历史里程超过 OEM 曲线保留的 ~100 km 时，用曲线全段平均电耗缩放长期平均（`EnergyCenterReader.availableRate()`）。
- **校准后立即对齐**：`rate()` 被校准改变超过 3% 时（`recalibrated` 标记）下一次采样直接把 `estimate` 对齐到目标；状态文件追加 `ESTIMATE_EPOCH`（2），旧版（无该字段）状态在升级后首次采样对齐一次，不再需要慢速追赶几十公里。v0.1.0 等更早格式保持上游平滑行为。
- **能耗库权限自愈**：车机在部分重启 / Room checkpoint 后把 `energycenter` 重置为 `660 system:system`，应用随之读不到库（此前静默回退功率积分）。`EnergyCenterReader` 现检测不可读时经本机调试服务 `chmod 644`（限频 60 s），并先清理旧缓存 WAL 再拷贝，避免主库与 WAL 错配。
- 版本号 `versionCode 30 / versionName 1.0.2`；单元测试 440 → 464 条（新增 `recentCalibration()`、`historyCalibration()`、`calibrationEpoch()`）；`verify_yunduo.py` 新增「近期电耗按最近 50 km OEM 口径校准」检查，实车 21/21 PASS（`CAR_DATA_OK`）。
- 预编译包：`prebuilt/YunduoRange-v1.0.2.apk`。

## v1.0.1（2026-12-31）

- **预估续航改回上游算法**：`RangeModel.rate()` 恢复「先验 + 长期平均 + 最近 50 km 滚动窗口」融合，删除 `recentRate` 字段与注入逻辑；`Reading.message()` 文案恢复「将根据车辆实时状态显示预估续航里程」。
- **近期电耗改回上游算法**：`Reading.avg` 恢复 `RecentEnergy.average()`，`SummaryPage` 卡片文案改回「最近 50 km」。
- 删除 `RangeModel.calibrateHistory()`、`EnergyHistory.calibrate()`、`RecentEnergy.calibrate()`；`RangeService` 不再向模型注入 `recent20`，`dumpsys` 诊断行去掉 `recent=`。
- 保留：OEM `Point.total_y` 计数器口径（行程能耗 / 本月电量 / 长期平均）、`Journey.calibrate()`、`RangeModel.calibrateMonth()`、`EnergyCenterReader`。
- 诊断：`dumpsys ... prop get/set <id>` 透传 `CarPropertyManager.getIntProperty/setIntProperty`（排查脱手提醒时加入）。
- 版本号 `versionCode 29 / versionName 1.0.1`；单元测试 454 → 440 条；`tools/yunduo/verify_yunduo.py` 断言改为「预估续航按融合电耗估算」。
- 预编译包：`prebuilt/YunduoRange-v1.0.1.apk`。

## v1.0.0（2026-12-29）

首个开源发布：**五菱宝骏云朵车机续航与能耗统计 App（YunduoRange）**，基于上游 [StarRange v0.1.1](https://github.com/Echan1208/SGMW-Starlight_StarRange)（`101b199`，MIT）。

### 适配宝骏云朵（Android 9 / MT8666 / API 28）

- 修复启动闪退：API 30 `WindowInsetsController`、API 29 `GradientDrawable.setPadding` / `CarServiceLifecycleListener`、`android.car` 编译期硬引用全部改为反射 / 回退；`VehicleReader` 零硬引用。
- 顶部标题避让：Android 9 `getSystemWindowInsetTop()` 恒为 0，按 `status_bar_height=102 px` 手动 `paddingTop`（实测标题 y=126）。
- 车辆权限：`/system/priv-app/` + priv-app 白名单，放行 `CAR_VENDOR_EXTENSION` / `CAR_MILEAGE` / `CAR_DYNAMICS_STATE`。
- 云朵 VHAL 映射：`CAR_SPEED`、`CURRENT_GEAR`（1/2/3 → 12/14/10）、`VEC_CURRENT_POWER`、`VEC_INSTANT_CURRENT`、`VEC_CURRENT_VOLTAGE`、`ENERGY_SOC_VALUE`、`AVAILABLE_BATTERY_ENERGY`、`PERF_ODOMETER`、`REMAIN_ODO` 等；`busReady()` 语义反转；仅拒 `STATUS_ERROR`；P 挡用 `V×I` 兜底待机功率。
- 能耗数据源：读取 OEM Room 库 `com.sgmw.lingos.setting / energycenter`，输出近 20 km 平均电耗并用于预估续航（`可用能量 ÷ 近期电耗 × 100`），读不到时回退上游融合算法。

### 能耗口径校准（全部锚定 OEM 累计净电量 `Point.total_y`）

- 行程能耗：`VEC_CURRENT_POWER` 只含驱动端（低估约 45%），改用 `total_y` 喂给 `BatteryFlow` 计数器对账；新增 `Journey.calibrate()` 按 OEM 端到端差分幂等缩放分项（系数限 0.5–3）。
- 消耗续航：`Part.cltcKm` 改为 `100 × 净电量 ÷ 当前电耗率`，不再用 SOC 掉格 × CLTC 标度（原放大约 2.3 倍）。实车「自上次充电后」9.1 km / 3.9 km / 7.9 → 4.1 km / 3.9 km / 13.9 kWh/100km。
- 本月消耗电量：改用 `EnergyCenterReader.kwhBetween(oemX − monthlyKm)` + `RangeModel.calibrateMonth()`；`kwhBetween` 增加 `baseX − startX > 0.5 km` 边界。实车由偏高 20–25% 修正为 30.48 km / 4.064 kWh / 13.33。
- 长期平均电耗：`RangeModel.calibrateHistory()` → `EnergyHistory.calibrate()` + `RecentEnergy.calibrate()`；实车「平均」8.66 → 13.33 kWh/100km。

### 界面裁剪（按车主需求）

- **移除悬浮窗组件**：删除 `Overlay` / `SideGauge` / `GaugeView` / `WallpaperTone` / `BarVisibility` / `StatusContext` / `BluetoothCalls`；manifest 去掉 `SYSTEM_ALERT_WINDOW`、`PACKAGE_USAGE_STATS`；`RangeService` 只保留采样、校准、落盘与 `dumpsys`。
- **移除设置页**：`Dashboard` 只保留「行程汇总」「行程能耗」两项导航；`MainActivity` 删除组件权限引导、组件学习记录、自动授权等分支；`SummaryPage` 去掉「恢复里程统计」按钮；`Boot` 始终启动服务。
- **去掉侧栏署名**：删除左下角 GitHub 图标与 `Echan1208` 文字（上游版权仍完整保留在 `LICENSE` 与 README 致谢中）。
- 版本号 `versionCode 28 / versionName 1.0.0`；单元测试由 508 条变为 **454 条**（移除 `BarVisibility` 相关 54 条）。

### 安装与工具

- 新增 `SelfInstall`：首次启动弹「云朵车机适配」，经车机自带 adbd（`127.0.0.1:5557`，root）写入 priv-app、独立白名单 XML、放行能耗库后重启。
- `tools/yunduo/`：`install_privapp.py`（部署，已实车验证）、`verify_yunduo.py`（20 项只读验收）、`monitor_yunduo.py`（实时监测）、`probe_yunduo.py`（全量 VHAL 探测）、`merge_whitelist.py`、`privapp-permissions-starrange.xml`、`yunduo_vhal_named.txt`（382 项属性命名）。
- 脚本去掉硬编码 IP，改为 `--host` / `ADB_HOST` 必填；ADB 路径按 `ADB` → `C:/Android/Sdk/platform-tools/adb.exe` → PATH `adb` 回退。

### 验证

- 单元测试：`OK 454 assertions and driving replays`。
- 实车验收：20/20 PASS，`VERDICT: CAR_DATA_OK`（`docs/verification-2026-12-29.txt`）；实车截图见 `screenshots/yunduo/`。
- 预编译包：`prebuilt/YunduoRange-v1.0.0.apk`，SHA-256 `10cf70c3a583de7bf169b01db3da194dc5505a5044272c5d4d1fa4bcedda1664`。

### 已知未验证

- `SelfInstall` 弹窗 → 提权 → 重启链路未单独实车复测（命令与已验证的电脑脚本方式等价）。

---

## 上游历史（Echan1208/SGMW-Starlight_StarRange）

- v0.1.1：支持混动版，一键开启组件权限。
- v0.1.0：首个公开版本（五菱星光 EV / 混动，Android 13）。
