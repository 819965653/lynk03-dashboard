# 模拟测试说明（sim）

不依赖车机 / 模拟器 / Android SDK，在普通电脑上验证 `lynk03-dashboard` 的核心逻辑与布局。

## 目录

| 文件 | 作用 |
|---|---|
| `SimTests.kt` | 126 项纯 JVM 断言：刻度几何/镜像、码表自适应字号、单位换算、档位映射、ECARX getter 映射、指示灯三态、投影开关释放策略、慢/快轮询诊断合并仿真、端到端场景 |
| `LayoutSim.kt` | AWT 渲染仿真图：`out/layout_speed_sim.png`（86/120/240 km/h 布局对比，旧逻辑 vs 新逻辑）、`out/telltales_sim.png`（指示灯三态 + 未接入横幅） |
| `run_all.sh` | 一键：编译检查 App 全部源码 → 跑测试 → 渲染仿真图 |
| `fetch_libs.sh` | 从 Maven Central 下载依赖 jar 到 `tools/lib`（约 199MB，已 gitignore） |
| `out/test_result.txt` | 最近一次测试输出留档（126 项全部通过） |

## 运行

```bash
# 仓库根目录
bash sim/fetch_libs.sh     # 首次需要，下载 kotlinc 1.9.0 与 Android 11 框架 jar 到 tools/lib
bash sim/run_all.sh        # 编译检查 + 126 项断言 + 两张仿真图
```

环境要求：JDK 17+（`java` / `javac` 在 PATH）、bash（Windows 用 Git Bash 即可）、curl。
依赖 jar 放在别处时用 `SIM_LIB=/path/to/lib bash sim/run_all.sh`。

## 测试的源码范围

- **直接测试线上代码**：`app/src/main/java/com/ak/lynk03dash/DashLogic.kt`（纯 Kotlin，无 Android 依赖），App 的
  `DashboardView` / `VehicleDataProvider` / `MainActivity` 都调用它。
- **编译检查**：`run_all.sh` 第 1 步用 `kotlinc 1.9.0` + Android 11 框架 jar（`android-all-11.jar`）
  编译全部 6 个 Kotlin 文件（含 Android 相关文件），确保改动可编译。
  说明：`R` 类在真实构建时由 aapt2/AGP 生成，这里用 `sim/.build/gen_stub` 的替身。
- 编译中间产物（`sim/.build`、`sim/out/*.class`、`sim/out/*.jar`）已 gitignore，仓库只保留源码与结果图。

## 依赖 jar（tools/lib，来自 Maven Central）

- `kotlin-compiler-1.9.0.jar`、`kotlin-stdlib-1.9.0.jar`、`kotlin-reflect-1.9.0.jar`、
  `kotlin-script-runtime-1.9.0.jar`、`trove4j-1.0.20200330.jar`、`annotations-13.0.jar`（kotlinc 运行所需）
- `android-all-11.jar` = `org.robolectric:android-all:11-robolectric-6757853`（Android 11 框架类，作编译期 android.jar 替身）
