# 数据口径与校准原理

[返回 README](../README.md)

本文讲清楚云朵版「数字为什么是这么算的」：之前哪些数字不对、根因是什么、现在如何用 OEM 的累计电量计数器把全车口径对齐。

## 1. 一句话结论

> 云朵的 `VEC_CURRENT_POWER` 只测**驱动端**，把整包电量低估约 35–45%；`V×I` 采样积分又和 OEM 的计量存在偏差。
> 因此所有「电量和能耗」口径统一改用 OEM 能耗曲线库里已经算好的**累计净电量计数器 `Point.total_y`** 做端到端差分；`V×I` 功率积分只保留在拿不到 OEM 库时的回退路径。

## 2. 数据源：OEM 能耗曲线库

- 路径：`/data/data/com.sgmw.lingos.setting/databases/energycenter`（Room / SQLite，`com.sgmw.lingos.setting` 是车机的「设置」应用）。
- 对应界面：车机「设置 → 车辆 → 能量 → 能耗曲线」。
- 关键表：

| 表 / 列 | 含义 |
|---|---|
| `Point.x` | 总里程（km） |
| `Point.y` | 该段区间电耗（kWh/100km，OEM 自己算的瞬时/分段值） |
| `Point.total_y` | **OEM 标定累计净电量**（kWh）—— 整包净输出，含驱动、空调、车机、低压负载，已扣回收。**本项目的能量标尺** |
| `Point.time` | 采样时间 |
| `HurryBrake` | 急刹记录表（本应用未使用） |

- 读法（`EnergyCenterReader`，30 s 共享缓存）：
  1. 把 `energycenter`、`-wal`、`-shm` 复制到应用 `cache/energycenter/`，再用 `SQLiteDatabase.OPEN_READONLY` 打开（只读调用方不需要写系统应用的 WAL/SHM）。
  2. 取最新点 `(x_last, total_y_last)`；取 `x ≥ x_last − 20` 的第一个点 `(baseX, baseTotal)`。
  3. `recent20 = (total_y_last − baseTotal) / (x_last − baseX) × 100`，要求跨度 ≥ 1 km 且结果落在 3–80 kWh/100km，否则记为 `NaN`。
- 权限前提：非 OEM 签名应用读不了该库，需要 `chmod 755` 父目录、`chmod 644 energycenter*`。车机在部分重启 / Room checkpoint 后会把主库重置为 `660 system:system`，v1.0.2 起 `EnergyCenterReader` 检测不可读时会经本机调试服务（`127.0.0.1:5557`，`AutoGrant.shell`）自动 `chmod 644`，限频 60 s；拷缓存前先删旧 `-wal`/`-shm`，避免与主库错配。

### 为什么不用 OEM 的 `Point.y`

`Point.y` 是 OEM 按路段平滑后的分段值，适合画曲线，不适合做「某段里程到底用了多少电」的累计对账。`total_y` 是单调累计的计数器，做差即可得到任意里程区间的净电量，且与「本月消耗电量」「行程能耗」「长期平均」天然同源。

## 3. 四个「数据不对」的现象与修复

### 现象 1：消耗续航远大于实际行驶（9.1 km vs 3.9 km）

- 旧逻辑：`消耗续航 = SOC 掉值 × (CLTC ÷ 100)`，即按标称 CLTC 电耗折算。
- 根因：云朵仪表 CLTC 标称电耗（约 11 kWh/100km 量级）低于真实净电耗（13–15），加上仪表 SOC 是 1% 步进整数，一次跳格就代表 ~3.8 km 续航，短途里误差被成倍放大（实车放大约 2.3 倍）。
- 修复：`Journey.Part.cltcKm` 改为 `100 × 行程净电量 ÷ 当前电耗率`（电耗率取融合值/近期值，3–100 之间有效）；行程过短（< 0.3 km 或无有效净电量）时保留 SOC 标度回退并显示 `—`。

### 现象 2：行驶能耗偏低（7.9 vs 实际约 13.9 kWh/100km）

- 旧逻辑：`BatteryFlow` 用 `VEC_CURRENT_POWER`（或 V×I）梯形积分得到净电量。
- 根因：`VEC_CURRENT_POWER` 只含驱动端，不含空调、车机、低压负载，积分结果只有 OEM 净电量的约 55%。
- 修复（`RangeService.sample()`）：
  ```java
  if (Double.isFinite(oemKwh)) { s.discharge = oemKwh; s.recovery = 0; }
  ```
  把 OEM 累计计数器作为 `Sample.discharge` 喂给 `RangeModel.accept()`，`BatteryFlow` 检测到计数器输入就走**计数器对账分支**（不再自行积分）；`recovery = 0` 是因为 `total_y` 本身已是净电量（已扣回收）。
  同时 `RangeService` 在每个新的曲线点出现时（`oemX != lastCalibrationX`）调 `Journey.calibrate(kwhBetween(odo − since.km), kwhBetween(odo − trip.km))`：
  ```java
  private static void scale(Span x, double target) {
      if (!Double.isFinite(target) || target <= 0 || !(x.kwh > 0.01)) return;
      double factor = target / x.kwh;
      if (factor < 0.5 || factor > 3) return;          // 防异常跳变
      x.kwh *= factor; x.detailKwh *= factor; x.regen *= factor;
      x.aux *= factor; x.park *= factor;
      for (Bin b : x.bins) b.kwh *= factor;           // 曲线分段一起缩放
  }
  ```
  - **幂等**：`factor = target / x.kwh`，对齐后再对齐系数为 1。
  - **能纠错存量**：旧版本存下来的偏低行程，下次出现曲线点自动被拉回。
  - **限幅 0.5–3**：防止曲线保留范围不够时把数拉飞。

### 现象 3：本月消耗电量偏高 20–25%（8.8 km 报 1.5 kWh）

- 旧逻辑：`monthlyKwh` 由每次采样的净电量按时间份额累加，把驱动积分、回馈、驻车负载等不同标度混在一起。
- 修复（`RangeModel.calibrateMonth` + `EnergyCenterReader.kwhBetween`）：

  ```java
  double monthKwh = EnergyCenterReader.kwhBetween(this, oemX - model.monthlyKm);
  if (Double.isFinite(monthKwh)) model.calibrateMonth(monthKwh);
  ```
  `kwhBetween(context, startX)`：在曲线里找 `x ≥ startX` 的第一个点做基线，返回 `total_y_last − base`。**边界保护**：若 `baseX − startX > 0.5 km`（说明月初位置已超出曲线保留范围），返回 `NaN` 不校准，避免把更早的行驶算进本月。
  `calibrateMonth` 置位 `monthCalibrated = true` 后，`consume()` 停止累加月度积分；跨月 `periods()` 重置时清掉该标记，下个新曲线点再校准。

### 现象 4：长期平均 8.7 偏低（应为 13.3）

- 旧逻辑：图表「平均 x.x kWh/100km」取 `EnergyHistory.average()`，其 `netKwh` 来自功率积分（只有真实值的 ~65%）。
- 修复：`RangeModel.calibrateHistory(kwh)` → `EnergyHistory.calibrate(net)` 用 `Point.total_y` 的区间差分覆盖净电量；`RangeModel.calibrateRecent(kwh)` → `RecentEnergy.calibrate(targetRate)` 把最近 50 km 滚动桶缩放到 OEM 同里程电耗（系数限 0.5–3，幂等）。`RangeService.sample()` 在每个新曲线点调用两处校准；当历史里程超过 OEM 曲线保留的 ~100 km 时，`EnergyCenterReader.availableRate()` 返回曲线全段平均电耗，按 `rate × history.distance() / 100` 缩放长期平均。
- 2026-12-31 曾在 v1.0.1 删除两处校准，实车立即出现「近期电耗 8.57 vs OEM 12.8、满电续航 458 km」；v1.0.2 恢复并保留上游融合结构（见第 5 节）。
- 结果：实车「近期电耗」由 8.57 → **12.8**（最近 50 km OEM 差分），长期平均回到 ~13.4，满电续航从 458 km 回到 ~358 km。

## 4. 校准后的口径关系（互相验算）

设 OEM 曲线最新点 `(X, T)`、累计净电量计数 `T = total_y`，任意起点里程 `x0` 的 OEM 差分记作 `ΔT(x0) = T − total_y(first point ≥ x0)`：

| 指标 | 公式 | 实车数值（2026-12-29） |
|---|---|---|
| 近 20 km 电耗（仅用于对账） | `(T − total_y(first ≥ X−20)) / Δx × 100` | 12.49 kWh/100km |
| 预估续航 | `100 × 可用能量(39.00) / rate()`（上游融合电耗） | 以当前 `rate` 为准 |
| 自上次充电后 · 行驶能耗 | `ΔT(odo − since.km) / since.km × 100` | `4.045 / 30.48 × 100 = 13.27` |
| 自上次充电后 · 消耗续航 | `100 × 4.045 / rate()` | `100 × 4.045 / 13.3 ≈ 30.4 km` |
| 本月消耗电量 | `ΔT(odo − monthlyKm)` | 4.064 kWh（本月 30.48 km → 13.33 kWh/100km） |
| 长期平均（图表参考线） | 上游 `EnergyHistory`（净电量 ÷ 里程） | 以运行时 `historyAvg` 为准 |
| 行程分项合计 | `驱动 + 空调 + 驻车 − 回收` 经同一 `factor` 缩放 | 5.58 + 1.52 + 2.60 − 3.06 ≈ 4.05 kWh（分项覆盖区间略有差异） |

对应验收断言（`tools/yunduo/verify_yunduo.py`）：

- `预估续航按融合电耗估算`：`3 ≤ rate ≤ 100` 且 `energyKm ≈ 100 × usable / rate`。
- `行程能耗与消耗续航口径自洽`：`3 ≤ 行驶能耗 ≤ 30`，`|行驶能耗 − 融合电耗| < 0.5 × 融合电耗`，`|100×kWh/融合电耗 − 消耗续航| < 0.5 × 消耗续航`。
- `本月消耗电量与里程口径自洽`：`3 ≤ 100×monthKWh/monthKm ≤ 30` 且与近 20 km 同量级。
- `长期平均电耗与 OEM 口径自洽`：`historyKm ≥ 10` 且 `3 ≤ avg ≤ 30` 且与近 20 km 同量级。

## 5. 预估续航与近期电耗：上游融合结构 + OEM 窗口校准

2026-12-31 起，`RangeModel.rate()` 保持上游 StarRange 的融合实现，但喂入的长期平均与最近 50 km 窗口都锚定 OEM 计数器（v1.0.1 未校准导致两项读数偏低，v1.0.2 修复）：

```java
double rate() {
    double prior = priorRate(), longRate = history.average(), longKm = history.evidence();
    ...
    double recent = energy.average();
    if (Double.isFinite(recent)) {
        double share = RECENT_SHARE * Math.min(1, energy.measuredDistance() / RecentEnergy.WINDOW);
        ...
        base += share * (clip(recent, 0.6 * base, 1.6 * base) - base);
    }
    return base >= 3 && base <= 100 ? base : Double.NaN;
}
```

- 融合顺序：先验（CLTC×75%）按 `PRIOR_KM=50` km 证据衰减 → 长期平均（`EnergyHistory.calibrate`）→ 最近 50 km 滚动窗口（`RecentEnergy.calibrate`，满 50 km 时占 50%，样本少按比例降低，并限制在 0.6–1.6 倍）。
- 两个窗口都按 `EnergyCenterReader.kwhBetween(oemX − 窗口里程)` 做同里程差分：最近 50 km 用 50 km 差分，长期平均用 `history.distance()` 差分（超出曲线范围时用全段平均电耗缩放）。
- `Reading.avg`（行程汇总的「近期电耗」）显示 `RecentEnergy.average()`（已校准），卡片文案「最近 50 km」，满 3 km 才显示。
- 云朵 OEM 的 `recent20` 仍由 `EnergyCenterReader` 读取并写日志，但只用于对账与 `availableRate()` 参考，不再直接决定预估续航与近期电耗。
- 实车验证口径：`verify_yunduo.py` 检查 `energyKm ≈ 100 × usable / rate`、行程消耗续航与 `rate` 一致，以及长期平均与 OEM 差分同量级。

## 6. 驻车功率与 `auxKw`

- 云朵 P 挡时 `VEC_CURRENT_POWER` 恒报 0，改用 `V×I` 兜底：实测待机约 `325.9 V × 0.7–0.8 A ≈ 0.23–0.26 kW`。
- `auxKw`（空调与设备功率学习值）在静止时按待机功率逐步学习，实车收敛在 0.24–0.26 kW；`空调与设备` 电量 = `auxKw × 行驶时长` 的估算。
- 分项「驻车用电」由 OEM 计数器把停车期间的车机 + 空调 + 低压负载全部计入，所以短途（本次 30.5 km 里停车占比高）驻车项 2.60 kWh、占 27% 属正常，连续行驶后占比回落。

## 7. 边界与回退

| 情况 | 行为 |
|---|---|
| `energycenter` 库不可读（无权限 / 被清 / 格式变化） | `EnergyCenterReader` 先经本机调试服务自愈 `chmod 644`（60 s 限频）；仍失败则全部返回 `NaN`，`BatteryFlow` 回退 `V×I` 功率积分，行程 / 本月 / 长期 / 近期电耗保持上一次校准值或积分值（偏低约 35%，不崩） |
| 曲线保留范围短于统计窗口（如本月里程 > 曲线里程） | `kwhBetween` 的 `baseX − startX > 0.5 km` 保护返回 `NaN`，本月/行程保持上一次校准值或积分值，不会把旧里程算进来 |
| 校准系数超出 0.5–3 | 丢弃本次校准，等下一个曲线点 |
| 车辆信号瞬时异常（里程回退、SOC 跳变 > 12%、超速里程） | `RangeModel.accept()` 直接丢弃该样本 |
| 电量高出厂标定漂移 | `total_y` 是 OEM 自家计数器，与仪表同源，不做二次拟合 |

## 8. 源码位置

| 逻辑 | 文件 |
|---|---|
| 读 OEM 库、`recent20`、`kwhBetween`、`availableRate`、权限自愈 | `src/.../EnergyCenterReader.java` |
| 采样注入、四处校准入口（行程 / 本月 / 最近 50 km / 长期） | `src/.../RangeService.java`（`sample()`） |
| `rate()`（上游融合）、`calibrateMonth`、`calibrateRecent`、`calibrateHistory` | `src/.../RangeModel.java` |
| 行程分项与 `calibrate` / `Part.cltcKm` | `src/.../Journey.java` |
| 长期窗口与 `calibrate` | `src/.../EnergyHistory.java` |
| 滚动窗口与 `calibrate` | `src/.../RecentEnergy.java` |
| 计数器对账分支 | `src/.../BatteryFlow.java` |
| 对应单元测试 | `tests/RangeTest.java`：`monthCalibration()`、`recentCalibration()`、`historyCalibration()`、`calibrationEpoch()`、`dynamic()`、`journeys()`、`energyDomain()` |
