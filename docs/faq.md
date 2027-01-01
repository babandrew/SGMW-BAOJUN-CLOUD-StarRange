# 常见问题（FAQ）

[返回 README](../README.md)

## 安装与权限

**Q：一定要开无线 ADB 吗？**
是。首次适配要把应用放进 `/system/priv-app/` 并写白名单，唯一通道是车机自带的 adbd（`127.0.0.1:5557`，root）。装好之后日常使用不再需要 ADB，也不需要电脑。

**Q：会动原车的白名单文件吗？**
方式 A（自举）和方式 C（独立文件）只新增 `/system/etc/permissions/privapp-permissions-starrange.xml`，不动 OEM 的 `privapp-permissions-platform.xml`。方式 B 带 `--whitelist` 时会把节点合并进完整白名单再整体推回，执行前必须先从车机拉取最新的完整文件。

**Q：会不会把车机刷坏？**
写入的是三处：`/system/priv-app/StarRange/`、白名单 xml、能耗库的 `chmod`。都是可回滚的（见[卸载与回滚](install.md#卸载与回滚)）。风险点是适配中途断电或 root 操作失误，务必 P 挡、不要断电、风险自负。

**Q：装完重启后打开，弹窗还是「云朵车机适配」？**
说明 `CAR_VENDOR_EXTENSION` 仍未被授予。检查 `adb shell dumpsys package com.sgmwstarlight.starrange | grep codePath` 是否为 `/system/priv-app/StarRange`；若不是，用方式 B/C 重装。

**Q：升级 / 重装怎么保留数据？**
用「只换 APK」的方式覆盖（`install_privapp.py` 不带 `--whitelist`，或自举方式本身是替换系统 APK 后重启），不要 `pm uninstall`、不要清应用数据。卸载会清空全部记录。

**Q：官方 / 4S 会管吗？**
本项目是车主个人作品，与五菱 / 宝骏官方无关；修改系统分区可能影响质保，自行评估。

## 界面与功能

**Q：为什么没有状态栏悬浮窗 / 侧边电量条了？**
这是 v1.0.0 的主动裁剪：只保留「行程汇总」「行程能耗」两页和后台服务，去掉了 `Overlay` 等组件类与整个设置页。需要状态栏组件的请用[上游原版](https://github.com/Echan1208/SGMW-Starlight_StarRange)（仅适配星光 / Android 13）。

**Q：为什么没有设置页？**
同上是裁剪结果。可调项只剩行程能耗页的两个选择：「本次行程 / 自上次充电后」下拉、「续航 / 能耗」曲线切换，两者都会记住。

**Q：状态栏不再显示续航，怎么看？**
打开「里程记录」即「行程汇总」，第一行就是 `预估续航 xxx km` 与 `CLTC续航 xxx km`。应用只有两项导航，切换很快。

**Q：本次行程一直 0.0 km？**
本次行程从挂入 D 或 R 挡才开始；原地开空调、P 挡等待不计入。熄火关车机后清零。

**Q：为什么自上次充电后不是从 100% 开始算？**
它从「充电结束」开始累计，不是从 100%。中途补电识别不到时可能延续上次区间（车机充电休眠时靠时间、里程、SOC 变化辅助判断，小幅补电可能漏判）。

## 数据与口径

**Q：预估续航怎么算的？和仪表 CLTC 为什么差这么多？**
`预估续航 = 可用能量 ÷ 融合电耗 × 100`。融合电耗沿用上游 StarRange 结构：先验（CLTC×75%）+ 长期平均 + 最近 50 km 滚动窗口按里程加权，当前路况最多占 50%。云朵上长期与最近 50 km 窗口都按 OEM 累计净电量计数器做同里程差分校准（否则驱动端功率积分只有真实值约 65%，两项读数都会偏低）。CLTC 是原车按标称工况给的值，两者不同恰恰是价值所在 —— 实际电耗高时预估低于 CLTC，反之亦然。详见[数据口径与校准原理](calibration.md)。

**Q：近期电耗显示 `—`，或明显偏低？**
先确认 `energycenter` 库可读（`adb shell stat -c '%a' /data/data/com.sgmw.lingos.setting/databases/energycenter` 应为 `644`；应用 v1.0.2 起会自动修复，日志 `EnergyCenter permission heal`）。若读数明显低于行程/本月电耗，检查是否被旧版（v1.0.1）覆盖安装且尚未重启车机生效。详见[数据口径与校准原理](calibration.md)。

**Q：「消耗续航」和「实际行驶」哪个才对？**
「消耗续航」= 这段路消耗的净电量按当前电耗率折算的公里数；「实际行驶」= 里程表差。两者接近说明当前电耗率与这段路实际电耗一致；差很多时看「行驶能耗」是否明显偏离「近期电耗」。两者都来自同一个 OEM 计数器。

**Q：「空调与设备」为什么标着「估算」？**
VHAL 只有 `HVAC_CURRENT_POWER`（空调关时为 0），没有完整的空调功率/开关/设定温度读取权限。当前按停车待机功率学习值（`auxKw` ≈ 0.25 kW）× 行驶时长推算，属保守估计；想知道精确分项需要 OEM 自己的数据。

**Q：「驻车用电」占 27% 是不是错了？**
不是。OEM 的累计计数器把停车期间的车机、空调、低压负载全部计入，短途 + 停车占比高就会偏高（实车 30.5 km 里驻车 2.60 kWh，占 27%）；连续行驶后会回落。

**Q：「本月消耗电量」在月初显示 `—` 或旧值？**
月初还没新读数时显示 `—`。若本月里程已超出 OEM 曲线保留范围，`kwhBetween` 返回 `NaN` 跳过校准，保留上次值/积分值，不会把旧里程错算进本月。

**Q：数字和车机「设置 → 车辆 → 能量 → 能耗曲线」对不上？**
能耗曲线里的近 20 km 平均值就是本应用「近期电耗」的来源（同一个 SQLite 库），应一致；曲线显示的分段瞬时值与本应用的区间平均、分项不是同一个口径。以 `total_y` 差分核对最准。

## 构建与贡献

**Q：改了代码怎么部署到车机？**
```bash
./tests/run.sh
ANDROID_HOME=/c/Android/Sdk BUILD_TOOLS=36.0.0 PLATFORM='C:\Android\Sdk\platforms\android-36' \
  STARRANGE_KEYS='<仓库>/build/keys' OUT="$PWD/prebuilt/YunduoRange-v1.0.2.apk" bash build.sh
STARRANGE_APK=prebuilt/YunduoRange-v1.0.2.apk python tools/yunduo/install_privapp.py --host <车机IP> --port 5557
python tools/yunduo/verify_yunduo.py --host <车机IP> --port 5557
```

**Q：为什么我用自己 key 构建的包覆盖安装失败？**
签名不同。先按[卸载与回滚](install.md#卸载与回滚)删掉系统副本，再用你的包重新部署。

**Q：能跑在五菱星光或别的车上吗？**
不能直接用。星光（Android 13）请用上游原版；其它车型的 VHAL 属性 ID、权限模型、能耗库都可能不同，需要重新适配。
