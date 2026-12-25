# 领克 03（2025 款）仪表投影原型

把自定义仪表界面投到 2025 款领克 03（非 03+）的 12.3 英寸仪表盘上。
车机平台：`geely_fx11` / `CS11_A4` / Android 11，普通第三方 APK 可安装。

## 手机预览版（v0.2.0）

打开 App 即横屏全屏预览最终 UI（宝马 iDrive 风格定稿，`DashboardView.kt`，
1920x720 设计坐标等比缩放 letterbox 适配任意屏幕），模拟数据自动运行：
车速游走、转速联动、导航距离递减、歌词逐行、3 首歌封面主题色背景联动
（晚霞橙/深蓝/紫粉，切歌渐变过渡）、档位切换弹入动效+每档变色
（D蓝/R橙/N灰白/P红/M玫红，每约14秒自动演示一次）。
触摸交互：点档位徽章切档、点歌词卡切歌、点车辆开关车门（俯视小图标标红+提示）。
右上角「车机投影控制台」按钮进入原投影控制台，投影功能保留不变；
控制台里也可点「手机预览最终 UI」回到预览。

## 界面与布局（1920x720，宝马 iDrive 风格定稿）

视觉优先级：**码表 > 车辆模型 > 导航 > 歌词 > 油量/续航**

- **中央大码表**：220px 高对比白色车速数字（三位数自适应缩小不压 km/h 与档位徽章）+ km/h + 档位徽章（切换弹入动效、每档变色）；左右镜像对称弧形刻度（左车速 0–240 蓝、右转速 0–8 琥珀、红区 6.5–8），程序渲染、线性映射。
- **中央车辆模型**：运动姿态场景图（晚霞高速），车门/尾厢/转向/刹车状态图资产在 `assets/`，真实信号接入后按状态切换。
- **导航玻璃卡**：车辆左侧，转向箭头 + 距离 + 路名 + 进度条；限速牌在导航卡下方。
- **歌词玻璃卡**：车辆右侧，封面 + 歌名 + 当前歌词行 + 进度条；背景规划与封面主题色联动。
- **油量**右上角无边界组件（百分比 + 续航 + 渐变条）；**水温**左下角；左上角时间/车外温度；底部中央报警灯行 + 车门俯视图标；右下角总里程/Trip。

车机投影为**真实信号模式**（`VehicleDataProvider`：AOSP android.car + ECARX AdaptAPI 反射 + 高德广播 + GPS 兜底），读不到的信号显示 `--`、报警灯三态区分（亮/灭/未接入），不使用模拟数据；仅手机预览为 DEMO 演示数据并在界面顶部明确标注。

## 架构

纯 framework API，无 AndroidX、无第三方运行时依赖（仅 Kotlin stdlib）。

| 文件 | 职责 |
|---|---|
| `MainActivity.kt` | 主屏控制台：设备信息、屏幕列表、开始/停止投影、信号诊断区；状态持久化与异常恢复；仅在实际投影过时才释放开关 |
| `DimProjection.kt` | 封装亿咖通 `DimNaviService` binder 调用（反射 `ServiceManager.getService`） |
| `PreviewActivity.kt` | 手机预览入口：横屏全屏 DEMO 预览 + 车机投影控制台入口 |
| `DashboardView.kt` | `DashState` 数据模型 + 1920x720 Canvas 仪表绘制（REAL / DEMO 双模式） |
| `VehicleDataProvider.kt` | 四通道真实车况读取（AOSP Car / ECARX AdaptAPI 反射 / 高德广播 / GPS 兜底）与诊断文本 |
| `DashLogic.kt` | 纯逻辑层（无 Android 依赖）：刻度几何、码表自适应字号、信号换算、ECARX 映射、指示灯三态、投影释放策略、诊断合并；供 App 与 JVM 模拟测试共用 |

投影原理（接口事实来自开源项目 DiPlay 的公开说明，见下）：

1. 仪表是 Android 副屏 `displayId=2`，1920x720，带 `FLAG_PRESENTATION`，
   普通 App 可用 `android.app.Presentation` 在上面显示。
2. 但仪表自有图层盖在上面，需先调用 `DimNaviService` 的
   `notifyDimProjectScreenSwitch(1)` 让其让位（binder 事务码 9，
   描述符 `ecarx.dimprotocol.custom.service.IDimNaviService`；事务码 10 读状态）。
3. 停止时顺序相反：先 dismiss Presentation，再 `notifyDimProjectScreenSwitch(0)` 释放。

安全默认：**不自动开启投影**，必须手动点按钮；停止、退出、Activity 销毁时一律释放开关。
投影状态写入 SharedPreferences，若 App 被杀导致未释放，下次启动会先尝试释放再进入界面。

## v0.5.1 修复与模拟测试（2026-12-24）

针对 v0.5.0 源码审查发现的问题做了修复，并补充不依赖车机的 JVM 模拟测试：

- **诊断页慢速信号闪烁**：非慢速轮次沿用上一轮诊断读数（`DashLogic.DiagnosticsMerge`），不再 3/4 时间显示 `--`。
- **未投影退出误发 switch(0)**：只有 Presentation 存活或 claim 已落盘时才向 `DimNaviService` 写 0（`ProjectionPolicy`）。
- **三位数车速重叠**：`SpeedLayout` 按实测宽度自适应字号（86→220px，120/240→约 166px），不压 km/h 与档位徽章。
- **GPS 权限授予后不生效**：`MainActivity.onRequestPermissionsResult` → `VehicleDataProvider.onPermissionsChanged()` 补注册。
- **未知报警灯与「关闭」同显**：指示灯三态（亮/灭/读不到=暗琥珀），真实模式任一安全灯读不到时顶部常驻「报警信号未接入 · 请勿行车依赖」。
- 其他：反射处 `catch (Throwable)` 防隐藏 API Error 带崩控制台；限速 60s 过期；AOSP 档位 16(GEAR_1) 不再误映射为 M；车门/胎压 AOSP area 掩码修正；投影开启 600ms 后真实读回开关状态；Manifest 去掉 `package` 属性适配 AGP 8（`build-manual.sh` 自动注入）；预览页控制台按钮改设计坐标定位不再压油量区；`String.format` 指定 `Locale.US`；`R.drawable.scene_sport`。
- 模拟测试：`sim/`（纯 JVM，126 项断言 + 布局仿真图），运行 `bash sim/fetch_libs.sh && bash sim/run_all.sh`。详见 `docs/FIXES-v0.5.1.md`。
- 源码审查报告（v0.5.0 基线）：`docs/源码分析报告-v0.5.0.md`。

## 参考项目与许可证

- **DiPlay**（https://github.com/shihabal3amri/DiPlay，GPL-3.0）：
  已在 2025 领克 03（geely_fx11 / Android 11）验证仪表投屏。
  本工程**只参考其公开的接口事实**（服务名、事务码、displayId），代码为独立实现，
  未复制 DiPlay 源码。若将来借用其代码，须遵守 GPL-3.0。
- amap-dim-bridge（Apache-2.0）：21 款领克 03 高德导航仪表桥接，思路参考。
- CarDesk：领克车机桌面，`AdaptAPI` 反射读车况的参考（后续接真实数据时用）。

## 构建

工具链（已装在 `~/workspace/tools/`）：Temurin JDK 17、Android SDK
（platforms;android-30、build-tools;30.0.3）、Gradle 8.7、Kotlin 1.9.0。

```bash
./build-manual.sh   # 容器内已验证：aapt2 + kotlinc + d8 + apksigner，产出 debug APK
./build.sh          # 标准 Gradle 构建（AGP 8.1.4 + Kotlin 1.9.0）
```

注：当前容器里 Gradle 依赖下载会被出口代理重置（Java TLS 连接被 reset，curl 正常），
所以容器内用 `build-manual.sh` 出包；在普通网络环境（自己电脑/Android Studio）用
`./gradlew assembleDebug` 即可。APK 产物：`app/build/outputs/apk/debug/app-debug.apk`。

## 实车验证步骤（务必停车、拉手刹时操作）

1. 把 `app-debug.apk` 拷到 U 盘或通过车机文件管理安装（车机需允许第三方 APK）。
2. 打开 App，主屏应显示：`MODEL=CS11_A4 DEVICE=msmnile_gvmq PRODUCT=geely_fx11`，
   屏幕列表里应有一块 `displayId=2 1920x720 ... PRESENTATION`，
   投影开关状态应能读到 0（读不到显示 -1）。
3. 点「开始投影到仪表」。预期：仪表切换为本 App 的深色界面，中央大码表显示真实车速（读不到显示 --），
   导航卡在车辆左侧、歌词卡在右侧，未接入时显示占位。
4. 点「停止投影（恢复原厂仪表）」。预期：仪表立刻恢复原厂界面。
5. 看日志（USB/无线 ADB 连车机时）：`adb logcat -s Lynk03Dash`
   关键日志：`notifyDimProjectScreenSwitch(1) transact=true`、`projection state=...`、
   `projection stopped: user`。

### 如何恢复原厂仪表

- 正常：App 内点「停止投影」。
- App 异常/被杀：重新打开 App，它会检测到未释放标记并自动释放开关；
  或重启车机（长按电源/熄火重启），投影开关为运行时状态，重启后恢复原厂。
- 若原厂导航正在用仪表，它可能抢回图层，这是预期行为（开关为整机共享）。

## 已知风险

- **未实车验证**：本原型只在容器内编译通过，未在真车上跑过。副屏 id、分辨率、
  binder 事务码均来自 DiPlay 对同款车机的公开记录，个体车机固件版本不同可能有差异。
- 投影开关整机共享：与原厂地图同时使用会互相抢占；行车中切勿操作本 App。
- 仪表是驾驶员正前方显示，界面内容不得分散注意力；真实信号未经实车核对前**绝不能当真实车速依赖**，
  界面已标注 MOCK。接真实数据前不要在行车时开启投影。
- 车机 OTA 升级后接口可能变化或收紧权限（平台签名要求等）。
- 车辆模型为 2D 示意，非原厂 3D 模型；车门/灯光状态以诊断区读数是否接入为准，未接入时不显示为正常。
