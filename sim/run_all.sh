#!/bin/bash
# 一键模拟测试（Windows Git Bash / Linux 均可）：
#   1) 用 kotlinc 1.9.0 + Android 11 框架 jar 编译 App 全部源码（编译检查）
#   2) 运行纯逻辑模拟测试 SimTests（126 项断言）
#   3) 渲染布局仿真图（码表三位数自适应、指示灯三态）
# 依赖：tools/lib 下的 jar（默认路径，可用 SIM_LIB 覆盖），先运行 bash sim/fetch_libs.sh 下载
set -e
cd "$(dirname "$0")/.."
ROOT=$(pwd)

LIB=${SIM_LIB:-$ROOT/tools/lib}
KC="$LIB/kotlin-compiler-1.9.0.jar;$LIB/kotlin-stdlib-1.9.0.jar;$LIB/kotlin-reflect-1.9.0.jar;$LIB/kotlin-script-runtime-1.9.0.jar;$LIB/trove4j-1.0.20200330.jar;$LIB/annotations-13.0.jar"
SRC=app/src/main/java/com/ak/lynk03dash
OUT=sim/out
BUILD=sim/.build
mkdir -p "$OUT" "$BUILD/gen_classes"

if [ ! -f "$LIB/kotlin-compiler-1.9.0.jar" ] || [ ! -f "$LIB/android-all-11.jar" ]; then
  echo "缺少依赖 jar：$LIB"
  echo "请先运行：bash sim/fetch_libs.sh"
  exit 1
fi

# R 类编译期替身（真实构建时由 aapt2 --java / AGP 生成，kotlinc 单独编译需要它）
if [ ! -f "$BUILD/gen_classes/com/ak/lynk03dash/R.class" ]; then
  mkdir -p "$BUILD/gen_stub/com/ak/lynk03dash"
  cat > "$BUILD/gen_stub/com/ak/lynk03dash/R.java" <<'EOF'
package com.ak.lynk03dash;
public final class R {
    public static final class drawable { public static final int scene_sport = 0x7f020001; }
}
EOF
  javac -d "$BUILD/gen_classes" "$BUILD/gen_stub/com/ak/lynk03dash/R.java"
fi

echo "[1/3] 编译 App 全部源码（kotlinc 1.9.0, jvm-target 1.8, Android 11 框架）..."
java -Xmx1g -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib \
  -cp "$LIB/android-all-11.jar;$LIB/kotlin-stdlib-1.9.0.jar;$BUILD/gen_classes" \
  -jvm-target 1.8 -d "$OUT/app_classes" "$SRC"/*.kt
echo "      OK: $(ls "$OUT/app_classes/com/ak/lynk03dash" | wc -l) 个 class"

echo "[2/3] 纯逻辑模拟测试..."
java -Xmx1g -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib \
  -cp "$LIB/kotlin-stdlib-1.9.0.jar" -jvm-target 1.8 -d "$OUT/sim.jar" \
  "$SRC/DashLogic.kt" sim/SimTests.kt
java -Dstdout.encoding=UTF-8 -cp "$OUT/sim.jar;$LIB/kotlin-stdlib-1.9.0.jar" sim.SimTestsKt

echo "[3/3] 布局仿真渲染..."
java -Xmx1g -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib \
  -cp "$LIB/kotlin-stdlib-1.9.0.jar" -jvm-target 1.8 -d "$OUT/layout.jar" \
  "$SRC/DashLogic.kt" sim/LayoutSim.kt
java -Djava.awt.headless=true -Dfile.encoding=UTF-8 -cp "$OUT/layout.jar;$LIB/kotlin-stdlib-1.9.0.jar" sim.LayoutSimKt
