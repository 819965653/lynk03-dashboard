# v0.5.1 修复与模拟测试说明（2026-12-24）

对应源码审查报告的问题清单；本次改动均在 `app/src/main/java/com/ak/lynk03dash/`，版本号 0.5.0 → 0.5.1（versionCode 9 → 10）。

## 1. 修复清单

| # | 问题 | 位置 | 修法 |
|---|---|---|---|
| P0-1 | 诊断页慢速信号 3/4 时间显示 `--`/「无通道」 | `VehicleDataProvider.pollOnce` + 新增 `DashLogic.DiagnosticsMerge` | 非慢速轮次不再用 null 覆盖慢速项诊断读数，`carryForward` 沿用上一轮；快照回填逻辑保持不变 |
| P0-2 | 没投影时退出控制台也发 `notifyDimProjectScreenSwitch(0)` | `MainActivity.stopProjection` + 新增 `ProjectionPolicy` | 仅当 `presentation != null` 或 `claim` 已落盘时才写开关；否则只记日志、不动整机共享开关 |
| P0-3 | 三位数车速压住 `km/h` 与档位徽章 | `DashboardView.drawSpeedGear` + 新增 `SpeedLayout` | 按 220px 实测宽度自适应：可用宽 280（x 818..1098，中心 958），两位保持 220px，三位等比缩小（约 166px） |
| P0-4 | 首次授权定位后 GPS 兜底不重注册 | `MainActivity.onRequestPermissionsResult` → `VehicleDataProvider.onPermissionsChanged()` | 授权回调补 `registerGps()`（带重复注册保护）并重试失败的 `probeAosp()` |
| P0-5 | 未知报警灯与「关闭」同显 | `DashboardView.drawTelltales` + `TelltaleLogic` | 三态：亮=正常色 / 灭=暗灰(alpha 46) / 读不到=暗琥珀(alpha 108)；真实模式任一安全灯未知时顶部常驻「报警信号未接入 · 请勿行车依赖」 |
| P1-1 | Manifest `package` 属性与 AGP 8 冲突 | `AndroidManifest.xml`、`build-manual.sh`、`app/build.gradle` | 删除 `package` 属性；`build-manual.sh` 生成临时清单副本注入 package 给 aapt2；Gradle 与手动构建统一 `jvm-target 1.8` |
| P1-2 | 反射只 catch Exception，隐藏 API 的 Error 会带崩控制台 | `DimProjection`、`VehicleDataProvider.probeChannels/probeAosp/probeEcarx` | 统一 `catch (Throwable)` 并记录异常类名；探测失败只写诊断状态 |
| P1-4 | 高德限速值永不过期 | `VehicleDataProvider` + `SignalMath.fresh` | 记录 `amapLimitAtMs`，60s 无广播自动过期；诊断页显示「已过期」 |
| P1-5 | AOSP 档位 16 误映射为 M | `SignalMath.aospGear` | 仅映射 1=N/2=R/4=P/8=D；16 是 GEAR_1（一档），返回 null；M 仅来自 ECARX 字符串 |
| P1-6 | 600ms 后「读回确认」文案未真正校验 | `MainActivity.startProjection` | 延时后真实调用 `getProjectionState()`，按 1/0/-1 给出三种结论 |
| P1-7 | 车门/胎压 AOSP area 掩码不对 | `VehicleDataProvider.readAospProperty` | 车门 `0, 0x01000000, 0x04000000, 0x10000000, 0x40000000`；胎压 `0,1,2,4,8` |
| P2 | 预览页控制台按钮 px 定位压住油量区 | `PreviewActivity` | 按 1920x720 设计坐标（左下空区 404, bottom 18）随屏幕缩放定位 |
| P2 | `String.format` 未指定 Locale | `DashboardView` | 时钟/里程/距离统一 `Locale.US` |
| P2 | `getIdentifier` 字符串查资源 | `DashboardView.buildStatic` | 改 `R.drawable.scene_sport` |
| P2 | 每帧分配填充层列表 | `DashboardView` | 提为 `companion object` 常量 `FILL_LAYERS` |
| P2 | 文档过期（README 仍列已删除的 ClusterView；CAR-TEST §7 仍写“全部模拟数据”） | `README.md`、`DESIGN.md`、`CAR-TEST.md` | 已同步为 v0.5.1 现状 |

未改（属规划/后续步骤）：导航与音乐真实接入、封面取色联动、报警弹窗、行车中驾驶员侧一键回原厂入口（建议后续加悬浮按钮/通知）。

## 2. 新增纯逻辑层 `DashLogic.kt`

无 Android 依赖，App 与测试共用同一份代码：

- `GaugeGeometry`：椭圆刻度几何（左右镜像、角度线性）
- `SpeedLayout`：码表自适应字号与重叠判定
- `TelltaleLogic` / `LampState`：指示灯三态与安全提示条件
- `ProjectionPolicy`：投影开关释放策略
- `DiagnosticsMerge`：慢/快轮询诊断读数合并
- `SignalMath`：车速/档位/油量/里程/驾驶模式/胎压/转向换算、范围校验、广播时效
- `EcarxSignalMap`：ECARX getter 名称映射

## 3. 模拟测试结果（`tools/sim/`，不依赖车机）

运行：`bash tools/sim/run_all.sh`（本机 JDK 21 + kotlinc 1.9.0 + Android 11 框架 jar）

1. **编译检查**：全部 6 个 Kotlin 文件用 kotlinc 1.9.0、`-jvm-target 1.8`、Android 11 框架类编译通过（33 个 class）。
2. **纯逻辑断言**：126 项全部通过，覆盖：
   - 刻度几何：椭圆方程、单位法线、左右镜像（x 和=1920、y 相等）、0 刻度/扫角/红区起点、线性映射（120 km/h → 顶点 (150,345)）
   - 码表布局：86 保持 220px 不重叠；120@220px 复现重叠（宽≈370，775..1141）；自适应后 100/120/188/240 均落在 818..1098，宽字体同样通过
   - 信号换算：AOSP 车速 m/s→km/h、档位 1/2/4/8/16/0、ECARX 档位字符串、油量 mL/容量与回退、里程 m→km 与负值丢弃、驾驶模式、胎压阈值、转向灯码、各量程、5s/60s 时效
   - ECARX getter 映射 33 条（含 4 条应返回 null 的干扰项）
   - 指示灯三态、未知提示条件（全有值不提示 / 任一未知提示）
   - 投影开关释放策略 4 种组合
   - 轮询仿真 8 tick：旧逻辑首次采样后 9 次空值（3/4 时间闪烁）→ 新逻辑 0 次；慢速值正常更新、快速轮次不闪回、首次采样前不伪造数据
   - 端到端 4 个场景（AOSP 全读到 / 全读不到 / 120 km/h / 导航退出后时效）
3. **布局仿真图**（AWT 真实字体度量）：
   - `tools/sim/out/layout_speed_sim.png`：86（220px）与 120/240（自适应约 166~168px）均在安全区内；旧逻辑 120@220px 明显压住 km/h 与档位徽章
   - `tools/sim/out/telltales_sim.png`：亮（红）/灭（暗灰）/读不到（暗琥珀）可区分，附顶部常驻横幅

## 4. 仍需实车确认

- `./gradlew assembleDebug` 与 `./build-manual.sh` 需在带 Android SDK 的环境各跑一次（本机无 SDK/aapt2，未实际出包）。
- 副屏参数（displayId=2 / 1920x720 / PRESENTATION）、`DimNaviService` 事务码 9/10、ECARX 单位（车速 km/h？里程 km？）、AOSP 属性权限与 area 掩码以实车回传为准。
