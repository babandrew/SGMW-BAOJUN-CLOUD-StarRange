# 五菱宝骏云朵车机续航与能耗统计 App（YunduoRange）

把开源项目 [StarRange](https://github.com/Echan1208/SGMW-Starlight_StarRange)（面向五菱星光 / Android 13）移植到 **宝骏云朵** 车机（MTK MT8666 / Android 9 / API 28 / arm64-v8a），并裁剪为**纯统计版**：只保留「行程汇总」与「行程能耗」两个页面，去掉悬浮窗组件与设置页，所有能耗口径统一锚定车机自带的 OEM 累计电量计数器。实车无线 ADB 全程验证。

![platform](https://img.shields.io/badge/平台-Android%209%20%2F%20API%2028-3ddc84)
![soc](https://img.shields.io/badge/车机-MTK%20MT8666-555)
![license](https://img.shields.io/badge/协议-MIT-blue)
![tests](https://img.shields.io/badge/单元测试-464%20断言-brightgreen)
![verify](https://img.shields.io/badge/实车验收-21%2F21%20PASS-brightgreen)

![行程汇总（实车 v1.0.0）](screenshots/yunduo/summary.png)

> 上图：宝骏云朵实车 v1.0.0（截图取自旧版口径），SOC 82%、近期电耗 12.5 kWh/100km → 预估续航 312 km，本月 30.5 km 消耗 4.1 kWh。v1.0.2 起沿用上游融合结构，长期与最近 50 km 窗口锚定 OEM 累计净电量计数器。
> 续航与能耗均为估算，**不构成行车依据**，请以原车仪表为准。

---

## 目录

- [它是什么](#它是什么)
- [适用车型与前提](#适用车型与前提)
- [功能](#功能)
- [快速开始（3 步）](#快速开始3-步)
- [三种安装方式](#三种安装方式)
- [界面与数据口径](#界面与数据口径)
- [教程与文档目录](#教程与文档目录)
- [相对上游改了什么](#相对上游改了什么)
- [自行构建与测试](#自行构建与测试)
- [仓库结构](#仓库结构)
- [已知边界](#已知边界)
- [免责声明与开源协议](#免责声明与开源协议)

---

## 它是什么

- **包名**：`com.sgmwstarlight.starrange`，桌面名称「里程记录」，安装包约 104 KB，纯原生 Android API，无第三方依赖、不联网、不申请定位。
- **形态**：一个只有两页的原生应用（行程汇总 / 行程能耗）。**没有悬浮窗、没有状态栏组件、没有设置页** —— 打开即看数据，后台前台服务负责采样与统计。
- **解决的问题**：上游版本在云朵车机上**启动即闪退**（Android 9 缺 API 29/30 方法、`android.car` 硬引用、车辆权限不足、状态栏遮挡、OEM 能耗库读不到、功率积分口径偏低）。本仓库逐项修掉，并用实车数据校准所有能耗口径。
- **来源**：衍生自 [Echan1208/SGMW-Starlight_StarRange](https://github.com/Echan1208/SGMW-Starlight_StarRange) v0.1.1（MIT）。上游版权完整保留（见 [LICENSE](LICENSE)），本适配同样以 MIT 开源。

## 适用车型与前提

| 项目 | 要求 / 实测环境 |
|---|---|
| 车型 | **宝骏云朵**（五菱宝骏云朵），车机 `alps/full_spm8666p2_64_car`，Android 9 / API 28 / `userdebug` |
| SoC / ABI | MTK MT8666，arm64-v8a |
| 屏幕 | 1920×1080，状态栏高 102 px |
| OEM 应用 | `com.sgmw.lingos.setting`（设置）、`SGMWCarService.apk`（VHAL 自定义属性 382 个） |
| 必须开启 | 车机 **无线 ADB 调试（端口 5557）**，且 `adbd` 以 root 运行（`userdebug` 固件默认如此） |
| 必须接触 | 首次适配会 `remount /` 可写、写入 `/system/priv-app/`、重启一次 |
| 不适用 | 五菱星光 / Android 13 请直接用[上游原版](https://github.com/Echan1208/SGMW-Starlight_StarRange)；其它车型未验证，不要刷 |

确认车机满足前提（电脑或手机 adb 均可）：

```bash
adb connect <车机IP>:5557
adb -s <车机IP>:5557 shell id                              # 期望 uid=0(root)
adb -s <车机IP>:5557 shell getprop ro.build.version.release  # 期望 9
```

## 功能

1. **行程汇总页**：预估续航（与仪表 CLTC 续航并排）、本次行程（里程 / 时长 / 电耗）、自上次充电后、生涯总计、近期电耗（最近 50 km）、当日里程、本月里程与消耗电量。
2. **行程能耗页**：本次行程 / 自上次充电后 双视角；续航与能耗双曲线（可点按查看任意位置数值）；能耗分项拆为 **驱动 / 空调与设备（估算）/ 动能回收 / 驻车用电**，并给出每项「折合续航」与占比；顶部有长期平均电耗参考线。
3. **预估续航沿用上游融合结构**：先验（CLTC×75%）+ 长期平均 + 最近 50 km 滚动窗口融合，`可用能量 ÷ 融合电耗 × 100`。云朵上长期平均与最近 50 km 窗口都按 OEM 累计净电量 `Point.total_y` 的同里程差分校准（驱动端功率积分只有真实值约 65%，不校准会偏低）。
4. **一套口径**：行程能耗、本月电量、长期平均锚定同一个 OEM 累计净电量计数器 `Point.total_y`，互相对得上（见[校准原理](docs/calibration.md)）。
5. **顶部避让**：Android 9 `getSystemWindowInsetTop()` 恒为 0，按 `status_bar_height=102` 手动 padding，标题不再被状态栏遮挡。
6. **单 APK 自举安装**：首次启动弹「云朵车机适配」，点一下即自动写入 `/system/priv-app/`、独立权限白名单与能耗库读取权限，重启完成适配。
7. **只读离线**：不写任何车辆信号；网络权限仅用于连接本机 `127.0.0.1:5557` 调试服务。

> **本版有意去掉的东西**（相对上游）：状态栏 / 侧栏悬浮窗组件、组件样式与位置设置、组件学习记录、组件权限引导、设置页。若需要状态栏续航组件，请使用上游原版（需五菱星光 / Android 13 环境）。

## 快速开始（3 步）

> 全程停车（P 挡）操作，适配过程中不要断电。

1. **下载**：[`prebuilt/YunduoRange-v1.0.2.apk`](prebuilt/YunduoRange-v1.0.2.apk)（SHA-256 见 [`prebuilt/SHA256SUMS`](prebuilt/SHA256SUMS)），拷到 U 盘或车机文件管理器。
2. **安装并打开**：在车机上安装 APK，打开桌面「里程记录」。首次启动弹出「云朵车机适配」，点 **一键完成适配**。
3. **等车机自动重启**（约 1 分钟）。重启后打开应用，两页数据齐全即完成；可用 `tools/yunduo/verify_yunduo.py` 跑 21 项验收确认。

如果第 2 步没有弹出「云朵车机适配」（说明权限已授予、或系统不是 Android 9、或 5557 未开 / 非 root），请改用[方式 B：电脑端一键脚本](docs/install.md#方式-b电脑端一键脚本已实车验证)。

## 三种安装方式

| 方式 | 适用场景 | 需要电脑 | 状态 |
|---|---|---|---|
| **A. 单 APK 自举**（推荐） | 车机已开 5557 无线 ADB，`adbd` 为 root | 不需要 | 已实现；命令序列与方式 B 等价，未单独实车复测 |
| **B. 电脑端一键脚本** | 车机已开 5557，想显式控制每一步 | 需要 | **已实车验证**：2026-12-31 实车 21/21 PASS |
| **C. 手动 adb 命令** | 想搞清原理或排查故障 | 需要 | 文档给出逐条命令 |

> 方式 A 的 `SelfInstall` 与方式 B 做的是同一组写入（同一签名、同一目标路径、同一权限节点），方式 B 已实车验证；方式 A 的弹窗一键链路尚未在实车上单独走通（复测需先卸载系统副本）。异常时回退方式 B。

逐步操作、卸载与回滚、报错排查见 **[docs/install.md](docs/install.md)**。

## 界面与数据口径

| 卡片 / 字段 | 含义 | 云朵上的口径 |
|---|---|---|
| 预估续航 | 还能跑多远 | 上游融合算法：`可用能量 ÷ 融合电耗 × 100`，与 CLTC 并排显示 |
| CLTC 续航 | 原车电动续航 | 直接读仪表字段（`REMAIN_ODO`） |
| 本次行程 / 自上次充电后 · 行驶能耗 | 净电量 ÷ 实测里程 × 100 | 分项按 OEM 计数器端到端差分幂等缩放校准 |
| 消耗续航 | 行程消耗的续航 | `100 × 净电量 ÷ 当前电耗率`（不再用 SOC × CLTC 标度换算） |
| 近期电耗 | 最近 50 km 滚动电耗 | 上游 `RecentEnergy` 最近 50 km 窗口，按 OEM `Point.total_y` 同里程区间差分校准，满 3 km 显示 |
| 本月消耗电量 | 本月累计用电 | `total_y(now) − total_y(里程 = 本月起点)`，覆盖本月里程区间 |
| 平均（能耗页参考线） | 长期平均电耗 | `EnergyHistory` 净电量按 OEM 差分校准，与曲线、预估共用同一能量标度 |
| 空调与设备（估算） | 非驱动负载 | 静止待机功率学习（`auxKw`）+ 行驶时长推算 |

完整公式、为什么这么算、实车前后对比见 **[docs/calibration.md](docs/calibration.md)**。

### 实车截图

| 行程能耗 · 能耗曲线与分项 | 行程能耗 · 续航曲线 |
|:---:|:---:|
| <img src="screenshots/yunduo/energy-use.png" width="464"> | <img src="screenshots/yunduo/energy-range.png" width="464"> |

上图（自上次充电后）：30.5 km 实际行驶 / 13.3 kWh/100km，消耗续航 32.4 km；能耗分项 驱动 5.58 kWh（58%）、空调与设备 1.52 kWh（16%）、动能回收 −3.06 kWh（−32%）、驻车用电 2.60 kWh（27%）；平均参考线 13.3 kWh/100km。

## 教程与文档目录

| 文档 | 内容 |
|---|---|
| [docs/install.md](docs/install.md) | **安装教程**：三种方式逐步操作、验证、卸载与回滚、故障排查 |
| [docs/usage.md](docs/usage.md) | **使用教程**：两个页面的每一项数字、手势、能耗说明、日志诊断 |
| [docs/calibration.md](docs/calibration.md) | **数据口径与校准原理**：4 个「数据不对」现象的根因、OEM 计数器方案与实车对比 |
| [docs/development.md](docs/development.md) | **开发指南**：环境依赖、构建、464 断言、22 个源文件地图、部署与发布流程 |
| [docs/yunduo-adaptation.md](docs/yunduo-adaptation.md) | **云朵适配技术笔记**：API 兼容清单、priv-app 权限、VHAL 属性映射表、裁剪说明、已知边界 |
| [docs/faq.md](docs/faq.md) | 常见问题 |
| [docs/algorithm.md](docs/algorithm.md) | 上游算法说明（融合学习、行程、星光信号表），云朵上作为回退路径 |
| [docs/verification-2026-12-31-v102.txt](docs/verification-2026-12-31-v102.txt) | **v1.0.2 实车 21 项验收**原始输出（`CAR_DATA_OK`：近期电耗 12.58 / 融合电耗 13.00 / 预估 67.5 km） |
| [docs/verification-2026-12-31.txt](docs/verification-2026-12-31.txt) | v1.0.1 实车 20 项验收原始输出（`CAR_DATA_OK`） |
| [docs/verification-2026-12-29.txt](docs/verification-2026-12-29.txt) | v1.0.0 实车 20 项验收原始输出（`CAR_DATA_OK`） |
| [CHANGELOG.md](CHANGELOG.md) | 版本记录 |

## 相对上游改了什么

| 类别 | 上游（五菱星光 / Android 13） | 云朵版（本仓库） |
|---|---|---|
| 系统 | Android 13 | Android 9 / API 28 / MT8666 |
| 崩溃修复 | 直接调用 API 30 `WindowInsetsController`、API 29 `GradientDrawable.setPadding`、`CarServiceLifecycleListener`、编译期引用 `android.car` | 全部反射 / 回退；`StateListDrawable + InsetDrawable`；API 28 `ServiceConnection` + 反射 `Car.connect()`；零 `android.car` 硬引用 |
| 状态栏 | 系统自动避让 | 按 `status_bar_height=102` 手动 `paddingTop` |
| 车辆权限 | 普通安装 | `CAR_VENDOR_EXTENSION` 等属 `signature\|privileged` → `/system/priv-app/` + 独立白名单 XML |
| VHAL | 星光 F511C 属性 | 云朵自定义属性（`CAR_SPEED`、`CURRENT_GEAR 1/2/3`、`VEC_CURRENT_POWER`、`VEC_INSTANT_CURRENT`、`VEC_CURRENT_VOLTAGE`、`ENERGY_SOC_VALUE`、`AVAILABLE_BATTERY_ENERGY`、`PERF_ODOMETER`、`REMAIN_ODO` 等）；`busReady()` 语义反转；仅拒 `STATUS_ERROR`；P 挡用 V×I 兜底 |
| 电耗数据源 | 车辆信号融合 | 读 OEM Room 库 `energycenter`：累计净电量计数器 `Point.total_y`（行程 / 本月 / 长期 / 最近 50 km 窗口全部按同里程区间差分校准）；预估续航用上游融合结构 |
| 能耗口径 | `V×I` 功率积分 | 云朵 `VEC_CURRENT_POWER` 只含驱动端（低估约 45%），全部改用 `total_y` 端到端差分校准（行程 / 本月 / 长期 / 滚动窗口） |
| 界面裁剪 | 状态栏/侧栏悬浮窗组件 + 设置页 + 组件权限引导 | **全部移除**：只保留「行程汇总」「行程能耗」两页，删除 `Overlay` / `SideGauge` / `GaugeView` / `WallpaperTone` / `BarVisibility` / `StatusContext` / `BluetoothCalls`，去掉 `SYSTEM_ALERT_WINDOW` / `PACKAGE_USAGE_STATS` 权限 |
| 安装 | 一键开启组件权限 | 自举写入 priv-app + 白名单 + 重启，或电脑脚本部署 |

细节逐条见 [docs/yunduo-adaptation.md](docs/yunduo-adaptation.md)。

## 自行构建与测试

不依赖 Gradle，数秒出包。

```bash
# 1. 离线单元测试：464 条断言 + 驾驶回放
./tests/run.sh

# 2. 构建（Linux / macOS；JDK 17）
./build.sh
# 云朵适配版实际使用 Build-Tools 36.0.0 + Platform android-36：
ANDROID_HOME=/c/Android/Sdk BUILD_TOOLS=36.0.0 \
  PLATFORM='C:\Android\Sdk\platforms\android-36' \
  STARRANGE_KEYS='<仓库绝对路径>/build/keys' \
  OUT="$PWD/prebuilt/YunduoRange-v1.0.2.apk" bash build.sh
```

- 首次构建会在 `~/.android/StarRange`（或 `STARRANGE_KEYS`）生成签名密钥；**密钥不入库**。自编译的包签名与 prebuilt 不同，覆盖安装前需先卸载系统副本。
- 部署到车机：`python tools/yunduo/install_privapp.py --host <车机IP> --port 5557`（环境变量 `STARRANGE_APK` 指定 APK 路径）。
- 实车验收：`python tools/yunduo/verify_yunduo.py --host <车机IP> --port 5557`（21 项，只读）。

环境、代码地图与发布步骤见 [docs/development.md](docs/development.md)。

## 仓库结构

```text
.
├── README.md                  项目主页与本教程总入口
├── CHANGELOG.md               版本记录
├── LICENSE                    MIT（含上游作者版权）
├── AndroidManifest.xml        包名 com.sgmwstarlight.starrange，v1.0.2
├── build.sh / install.sh      构建脚本 /（上游星光用）安装脚本
├── src/com/sgmwstarlight/starrange/   22 个 Java 源文件，约 4,000 行
├── res/                       图标资源
├── tests/                     464 断言离线测试（RangeTest.java + run.sh）
├── tools/yunduo/              云朵部署 / 验收 / 监测 / 探测脚本 + VHAL 清单
├── prebuilt/                  预编译 APK 与 SHA256SUMS
├── screenshots/               界面截图（yunduo/ 为实车截图）
└── docs/                      教程与文档（见上表）
```

## 已知边界

- **近期电耗是最近 50 km 滚动窗口**：跑高速 / 山路会带动预估续航变化；停车开空调窗口不更新，但 SOC 与可用电量下降仍实时扣减续航。
- **空调与设备是估算值**：`HVAC_CURRENT_POWER` 可读（空调关时 `[0]`），但空调开关 / 风速 / 设定温度等只读属性需 `CONTROL_CAR_CLIMATE`，未放行；当前由静止功率学习推算。
- **OEM 计数器把停车期间车机 + 空调 + 低压全部计入「驻车用电」**：短途占比会偏高，连续行驶后回落。
- **`ENVIROMENT_TMTEMPRATURE` 返回 0.0**：车机未标定，未使用。
- **382 个注册 VHAL 属性中实测 58 个活跃**：其余需主动 `getProperty`，清单见 `tools/yunduo/yunduo_vhal_named.txt`。
- **没有悬浮窗组件**：状态栏不再常驻显示续航，需要看时打开应用；这是本版的主动裁剪。
- **自举弹窗链路（方式 A）未单独实车复测**：命令与已验证的方式 B 等价。
- **仅适配宝骏云朵**：其它车型（含五菱星光）请勿直接刷入。

## 免责声明与开源协议

- 本项目为车主个人作品，**与五菱汽车 / 宝骏官方无关**，未获官方授权或认可。
- 续航与能耗均为**估算值**，不构成行车、充电或安全依据；请以原车仪表与实际充电条件为准。**请勿在驾驶时操作界面。**
- 首次适配需要写入系统分区并重启车机，存在变砖 / 丢配置风险，风险自负；操作前请确保车辆处于 P 挡且电量充足，过程中**不要断电**。
- 代码基于 [MIT License](LICENSE) 开源：上游版权归 **Echan1208** 所有，云朵适配与统计版裁剪同样以 MIT 提供。
- 上游项目：<https://github.com/Echan1208/SGMW-Starlight_StarRange>。
